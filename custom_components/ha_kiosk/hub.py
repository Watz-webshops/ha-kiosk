"""Device registry, pairing and live connections for HA Kiosk tablets."""

from __future__ import annotations

import asyncio
from dataclasses import dataclass, field
import hashlib
import hmac
import json
import logging
from pathlib import Path
import secrets
import time
from typing import Any

from aiohttp import web

from homeassistant.core import HomeAssistant, callback
from homeassistant.helpers.dispatcher import async_dispatcher_send
from homeassistant.helpers.storage import Store

from .const import (
    PAIRING_CODE_TTL,
    PAIRING_MAX_ATTEMPTS,
    SIGNAL_NEW_DEVICE,
    STORAGE_KEY,
    STORAGE_VERSION,
)

_LOGGER = logging.getLogger(__name__)

APK_DIR = Path(__file__).parent / "apk"


def _hash_token(token: str) -> str:
    return hashlib.sha256(token.encode()).hexdigest()


def read_apk_info() -> dict[str, Any] | None:
    """Return the bundled APK's version.json, or None when no APK is bundled."""
    info_file = APK_DIR / "version.json"
    if not info_file.is_file():
        return None
    info = json.loads(info_file.read_text())
    if not (APK_DIR / "ha-kiosk.apk").is_file():
        return None
    return info


AUTO_UPDATE_INTERVAL = 3600  # seconds between automatic update attempts per tablet
# An app update that reports "busy" this long without finishing counts as stuck: HA stops
# showing it as running and may try again (older apps never leave e.g. waiting_for_user).
UPDATE_STUCK_AFTER = 600
UPDATE_BUSY = ("downloading", "installing", "waiting_for_user")


@dataclass
class KioskDevice:
    """One paired tablet."""

    hub: KioskHub
    device_id: str
    name: str
    model: str
    token_hash: str
    state: dict[str, Any] = field(default_factory=dict)
    ws: web.WebSocketResponse | None = None
    pending: dict[str, asyncio.Future] = field(default_factory=dict)
    # Kept in HA, not on the tablet: smart plug that powers the charger, and the limits.
    options: dict[str, Any] = field(default_factory=lambda: {"charger_entity": "", "charge_min": 20, "charge_max": 80})
    # When HA last pushed an app update to this tablet (monotonic seconds).
    last_auto_update: float = -1e9
    # Settings.Secure.ANDROID_ID of the tablet: stays the same when the app is reinstalled, so a
    # re-paired tablet is recognised (1.5.3+; "" for tablets that never reported it).
    android_id: str = ""
    # Since when the tablet reports an update as busy (monotonic seconds), else None.
    update_busy_since: float | None = None

    def track_update_status(self) -> None:
        if self.state.get("update_status") in UPDATE_BUSY:
            if self.update_busy_since is None:
                self.update_busy_since = time.monotonic()
        else:
            self.update_busy_since = None

    @property
    def update_busy(self) -> bool:
        """An app update is running on the tablet (and not stuck)."""
        return self.update_busy_since is not None and time.monotonic() - self.update_busy_since < UPDATE_STUCK_AFTER

    @property
    def update_stuck(self) -> bool:
        return self.update_busy_since is not None and not self.update_busy

    @property
    def signal(self) -> str:
        return f"ha_kiosk_update_{self.device_id}"

    @property
    def connected(self) -> bool:
        return self.ws is not None and not self.ws.closed

    def as_store(self) -> dict[str, Any]:
        return {
            "device_id": self.device_id,
            "name": self.name,
            "model": self.model,
            "token_hash": self.token_hash,
            "android_id": self.android_id,
            "app_version": self.state.get("app_version"),
            "options": self.options,
        }

    @callback
    def notify(self) -> None:
        async_dispatcher_send(self.hub.hass, self.signal)

    async def async_send_command(self, command: str, **params: Any) -> bool:
        """Send a command to the tablet. Returns False when it is offline."""
        if not self.connected:
            _LOGGER.warning("Kiosk %s is offline; command %s dropped", self.name, command)
            return False
        await self.ws.send_json({"type": "command", "command": command, **params})
        return True

    @property
    def settings(self) -> dict[str, Any]:
        """Settings as last reported by the tablet."""
        value = self.state.get("settings")
        return value if isinstance(value, dict) else {}

    async def async_request(self, command: str, timeout: float = 10) -> str:
        """Send a command that the tablet answers (snapshot, screenshot); returns its data."""
        from homeassistant.exceptions import HomeAssistantError  # noqa: PLC0415

        request_id = secrets.token_hex(8)
        future: asyncio.Future = asyncio.get_running_loop().create_future()
        self.pending[request_id] = future
        try:
            if not await self.async_send_command(command, request_id=request_id):
                raise HomeAssistantError(f"{self.name} is offline")
            reply = await asyncio.wait_for(future, timeout)
        except TimeoutError as err:
            raise HomeAssistantError(f"{self.name} did not answer {command}") from err
        finally:
            self.pending.pop(request_id, None)
        if reply.get("error") or not reply.get("data"):
            raise HomeAssistantError(f"{self.name}: {reply.get('error') or 'no data'}")
        return reply["data"]

    @callback
    def resolve(self, reply: dict[str, Any]) -> None:
        future = self.pending.get(str(reply.get("request_id")))
        if future is not None and not future.done():
            future.set_result(reply)

    async def async_set_config(self, **settings: Any) -> None:
        """Change settings on the tablet; it confirms by sending its new state."""
        from homeassistant.exceptions import HomeAssistantError  # noqa: PLC0415

        if not await self.async_send_command("set_config", settings=settings):
            raise HomeAssistantError(f"{self.name} is offline")


class KioskHub:
    """Holds all paired devices and pending pairing codes."""

    def __init__(self, hass: HomeAssistant) -> None:
        self.hass = hass
        self._store: Store = Store(hass, STORAGE_VERSION, STORAGE_KEY)
        self.devices: dict[str, KioskDevice] = {}
        self._pairing: dict[str, dict[str, float]] = {}
        # HA user the tablets' dashboards are signed in as (created on first use).
        self.user_id: str | None = None

    async def async_load(self) -> None:
        self.apk_info = await self.hass.async_add_executor_job(read_apk_info)
        data = await self._store.async_load() or {}
        self.user_id = data.get("user_id")
        for item in data.get("devices", []):
            dev = KioskDevice(
                hub=self,
                device_id=item["device_id"],
                name=item["name"],
                model=item.get("model", ""),
                token_hash=item["token_hash"],
                android_id=item.get("android_id", ""),
            )
            if item.get("app_version"):
                dev.state["app_version"] = item["app_version"]
            dev.options.update(item.get("options") or {})
            self.devices[dev.device_id] = dev

    @callback
    def async_save(self) -> None:
        self._store.async_delay_save(
            lambda: {"user_id": self.user_id, "devices": [d.as_store() for d in self.devices.values()]}, 5
        )

    # ---- pairing ---------------------------------------------------------

    @callback
    def create_pairing_code(self, ttl: float = PAIRING_CODE_TTL) -> tuple[str, float]:
        now = time.time()
        self._pairing = {c: p for c, p in self._pairing.items() if p["expires"] > now}
        code = f"{secrets.randbelow(1_000_000):06d}"
        expires = now + ttl
        self._pairing[code] = {"expires": expires, "attempts": 0}
        return code, expires

    async def async_auto_update(self, dev: KioskDevice) -> None:
        """HA leads: a tablet running an older app than the one bundled here gets the update.

        Sent when the tablet connects or reports its state, at most once an hour per tablet, and
        not while an install is in progress. Off per tablet with the setting auto_update."""
        apk = getattr(self, "apk_info", None)
        code = dev.state.get("version_code")
        if not apk or not isinstance(code, int) or code >= int(apk.get("version_code", 0)):
            return
        if dev.settings.get("auto_update", True) is False:
            return
        if dev.update_busy:
            return
        now = time.monotonic()
        if now - dev.last_auto_update < AUTO_UPDATE_INTERVAL:
            return
        dev.last_auto_update = now
        _LOGGER.info("Updating app on %s: %s -> %s", dev.name, dev.state.get("app_version"), apk.get("version_name"))
        await dev.async_send_command("install_update")

    @callback
    def async_pair(
        self, code: str, device_id: str, name: str, model: str, android_id: str = ""
    ) -> tuple[str, str] | None:
        """Exchange a pairing code for (device token, device id). None when the code is wrong.

        A tablet that was paired before (same ANDROID_ID, e.g. after reinstalling the app) gets
        its old device id back, so it keeps its entities and settings instead of appearing twice."""
        now = time.time()
        entry = self._pairing.get(code)
        if entry is None or entry["expires"] < now:
            # Count the failure against every live code, so guessing burns them.
            for c in list(self._pairing):
                self._pairing[c]["attempts"] += 1
                if self._pairing[c]["attempts"] >= PAIRING_MAX_ATTEMPTS:
                    del self._pairing[c]
            return None
        del self._pairing[code]

        token = secrets.token_urlsafe(32)
        existing = self.devices.get(device_id)
        if existing is not None:
            existing.name = name or existing.name
        elif android_id:
            existing = next((d for d in self.devices.values() if d.android_id == android_id), None)
        if existing is not None:
            existing.token_hash = _hash_token(token)
            existing.model = model or existing.model
            existing.android_id = android_id or existing.android_id
            if existing.ws is not None and not existing.ws.closed:
                self.hass.async_create_task(existing.ws.close())
            self.async_save()
            existing.notify()
            return token, existing.device_id

        dev = KioskDevice(
            hub=self,
            device_id=device_id,
            name=name or "Kiosk tablet",
            model=model,
            token_hash=_hash_token(token),
            android_id=android_id,
        )
        self.devices[device_id] = dev
        self.async_save()
        async_dispatcher_send(self.hass, SIGNAL_NEW_DEVICE, dev)
        return token, device_id

    @callback
    def authenticate(self, device_id: str, token: str) -> KioskDevice | None:
        dev = self.devices.get(device_id)
        if dev is None:
            return None
        if not hmac.compare_digest(dev.token_hash, _hash_token(token)):
            return None
        return dev

    @callback
    def async_remove_device(self, device_id: str) -> None:
        dev = self.devices.pop(device_id, None)
        if dev is None:
            return
        self.hass.async_create_task(self.async_revoke_login(dev))
        if dev.connected:
            self.hass.async_create_task(dev.ws.close())
        self.async_save()

    # ---- signing the dashboard in (no login screen on the tablets) -----------

    def _login_client_name(self, dev: KioskDevice) -> str:
        return f"HA Kiosk tablet {dev.device_id}"

    async def async_kiosk_user(self):
        """The HA user "HA Kiosk" that tablets are signed in as; created when missing. It is a
        normal (non-admin) user; give it admin rights in Settings → People → Users if needed."""
        from homeassistant.auth.const import GROUP_ID_USER  # noqa: PLC0415

        user = await self.hass.auth.async_get_user(self.user_id) if self.user_id else None
        if user is None:
            user = await self.hass.auth.async_create_user("HA Kiosk", group_ids=[GROUP_ID_USER])
            self.user_id = user.id
            self.async_save()
            _LOGGER.info("Created HA user 'HA Kiosk' for signing in the tablets")
        return user

    async def async_access_token(self, dev: KioskDevice, remote_ip: str | None) -> tuple[str, int]:
        """A fresh access token for the tablet's dashboard (30 minutes; the app asks again)."""
        from datetime import timedelta  # noqa: PLC0415

        from homeassistant.auth.models import TOKEN_TYPE_LONG_LIVED_ACCESS_TOKEN  # noqa: PLC0415

        user = await self.async_kiosk_user()
        if not user.is_active:
            raise PermissionError("De gebruiker HA Kiosk is uitgeschakeld")
        name = self._login_client_name(dev)
        token = next((t for t in user.refresh_tokens.values() if t.client_name == name), None)
        if token is None:
            token = await self.hass.auth.async_create_refresh_token(
                user,
                client_name=name,
                token_type=TOKEN_TYPE_LONG_LIVED_ACCESS_TOKEN,
                access_token_expiration=timedelta(minutes=30),
            )
        access = self.hass.auth.async_create_access_token(token, remote_ip)
        return access, int(token.access_token_expiration.total_seconds())

    async def async_revoke_login(self, dev: KioskDevice) -> None:
        user = await self.hass.auth.async_get_user(self.user_id) if self.user_id else None
        if user is None:
            return
        name = self._login_client_name(dev)
        for token in list(user.refresh_tokens.values()):
            if token.client_name == name:
                self.hass.auth.async_remove_refresh_token(token)

    # ---- charging between a minimum and a maximum ---------------------------

    @callback
    def async_set_options(self, dev: KioskDevice, **options: Any) -> None:
        dev.options.update(options)
        self.async_save()
        dev.notify()
        self.hass.async_create_task(self.async_control_charger(dev))

    async def async_control_charger(self, dev: KioskDevice) -> None:
        """Switch the charger plug off at the maximum and on at the minimum battery level.
        Android apps cannot pause charging themselves, so HA does it with a smart plug."""
        entity_id = dev.options.get("charger_entity")
        battery = dev.state.get("battery")
        if not entity_id or battery is None:
            return
        state = self.hass.states.get(entity_id)
        if state is None or state.state not in ("on", "off"):
            return
        lo, hi = int(dev.options.get("charge_min", 20)), int(dev.options.get("charge_max", 80))
        service = None
        if battery >= hi and state.state == "on":
            service = "turn_off"
        elif battery <= lo and state.state == "off":
            service = "turn_on"
        if service:
            _LOGGER.info("Kiosk %s battery %s%%: %s %s", dev.name, battery, service, entity_id)
            await self.hass.services.async_call(
                "homeassistant", service, {"entity_id": entity_id}, blocking=False
            )

    # ---- live connection -------------------------------------------------

    async def async_handle_ws(self, request: web.Request) -> web.WebSocketResponse:
        ws = web.WebSocketResponse(heartbeat=30, max_msg_size=16 * 1024 * 1024)
        await ws.prepare(request)

        try:
            hello = await ws.receive_json(timeout=10)
        except Exception:  # noqa: BLE001 - any bad first frame ends the session
            await ws.close()
            return ws

        dev = self.authenticate(str(hello.get("device_id", "")), str(hello.get("token", "")))
        if hello.get("type") != "auth" or dev is None:
            await ws.send_json({"type": "auth_invalid"})
            await ws.close()
            return ws

        if dev.connected:
            await dev.ws.close()
        dev.ws = ws
        await ws.send_json({"type": "auth_ok", "name": dev.name})
        _LOGGER.info("Kiosk %s connected", dev.name)
        dev.notify()

        try:
            async for msg in ws:
                if msg.type != web.WSMsgType.TEXT:
                    continue
                try:
                    data = json.loads(msg.data)
                except ValueError:
                    continue
                if data.get("type") == "response":
                    dev.resolve(data)
                elif data.get("type") == "state" and isinstance(data.get("data"), dict):
                    old_version = dev.state.get("app_version")
                    dev.state.update(data["data"])
                    dev.track_update_status()
                    aid = dev.state.get("android_id")
                    if isinstance(aid, str) and aid and aid != dev.android_id:
                        dev.android_id = aid
                        self.async_save()
                    if dev.state.get("app_version") != old_version:
                        self.async_save()
                    dev.notify()
                    await self.async_control_charger(dev)
                    await self.async_auto_update(dev)
        finally:
            if dev.ws is ws:
                dev.ws = None
                dev.notify()
            _LOGGER.info("Kiosk %s disconnected", dev.name)
        return ws
