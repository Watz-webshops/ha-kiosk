"""HA Kiosk: serve the kiosk Android app from Home Assistant and control paired tablets."""

from __future__ import annotations

from pathlib import Path
import time
from typing import Any

import voluptuous as vol

from homeassistant.components import frontend, panel_custom, websocket_api
from homeassistant.components.http import StaticPathConfig
from homeassistant.config_entries import ConfigEntry
from homeassistant.core import HomeAssistant, ServiceCall, callback
from homeassistant.exceptions import HomeAssistantError
from homeassistant.helpers import config_validation as cv, device_registry as dr

from .const import DOMAIN, PANEL_URL_PATH, PLATFORMS, STATIC_URL
from .hub import KioskDevice, KioskHub, read_apk_info
from .views import ApkDownloadView, ApkVersionView, AuthTokenView, DeviceWebSocketView, PairView

FRONTEND_DIR = Path(__file__).parent / "frontend"
_HTTP_REGISTERED = f"{DOMAIN}_http_registered"


async def async_setup_entry(hass: HomeAssistant, entry: ConfigEntry) -> bool:
    hub = KioskHub(hass)
    await hub.async_load()
    hub.running_version = await hass.async_add_executor_job(_manifest_version)
    hass.data[DOMAIN] = hub

    # Views and static paths cannot be unregistered, so register them once per run.
    if not hass.data.get(_HTTP_REGISTERED):
        hass.http.register_view(ApkDownloadView())
        hass.http.register_view(ApkVersionView())
        hass.http.register_view(PairView())
        hass.http.register_view(DeviceWebSocketView())
        hass.http.register_view(AuthTokenView())
        await hass.http.async_register_static_paths(
            [StaticPathConfig(STATIC_URL, str(FRONTEND_DIR), cache_headers=False)]
        )
        websocket_api.async_register_command(hass, ws_info)
        websocket_api.async_register_command(hass, ws_companion_devices)
        websocket_api.async_register_command(hass, ws_invite)
        websocket_api.async_register_command(hass, ws_pairing_code)
        websocket_api.async_register_command(hass, ws_set_config)
        websocket_api.async_register_command(hass, ws_command)
        websocket_api.async_register_command(hass, ws_set_options)
        websocket_api.async_register_command(hass, ws_remove_device)
        _register_services(hass)
        hass.data[_HTTP_REGISTERED] = True

    await panel_custom.async_register_panel(
        hass,
        frontend_url_path=PANEL_URL_PATH,
        webcomponent_name="ha-kiosk-panel",
        sidebar_title="Kiosk-app",
        sidebar_icon="mdi:tablet-dashboard",
        module_url=f"{STATIC_URL}/ha-kiosk-panel.js?v={int(time.time())}",
        require_admin=True,
        config={},
    )

    _remove_retired_entities(hass, hub)
    await hass.config_entries.async_forward_entry_setups(entry, PLATFORMS)
    return True


# Retired entities: the device charge limit (1.2.0-1.4.0, needs a PC/adb) and "pin screen".
_RETIRED_KEYS = ("device_charge_limit", "charge_limit_status", "charge_limit_key", "charge_limit_on",
                 "charge_limit_off", "scan_charge_settings",
                 "pin_screen")  # 1.6.8: the screen is pinned only as device owner (no "App is pinned")


def _remove_retired_entities(hass: HomeAssistant, hub: KioskHub) -> None:
    from homeassistant.helpers import entity_registry as er  # noqa: PLC0415

    reg = er.async_get(hass)
    for dev_id in hub.devices:
        for key in _RETIRED_KEYS:
            for domain in ("switch", "sensor", "select", "text", "button"):
                if entity_id := reg.async_get_entity_id(domain, DOMAIN, f"{dev_id}_{key}"):
                    reg.async_remove(entity_id)


async def async_unload_entry(hass: HomeAssistant, entry: ConfigEntry) -> bool:
    unloaded = await hass.config_entries.async_unload_platforms(entry, PLATFORMS)
    if unloaded:
        frontend.async_remove_panel(hass, PANEL_URL_PATH)
        hub: KioskHub = hass.data.pop(DOMAIN)
        for dev in hub.devices.values():
            if dev.connected:
                await dev.ws.close()
    return unloaded


async def async_remove_config_entry_device(
    hass: HomeAssistant, entry: ConfigEntry, device_entry: dr.DeviceEntry
) -> bool:
    """Deleting the device in HA revokes the tablet's token."""
    hub: KioskHub = hass.data[DOMAIN]
    for domain, ident in device_entry.identifiers:
        if domain == DOMAIN:
            hub.async_remove_device(ident)
    return True


# ---- services ----------------------------------------------------------------


def _devices_for_call(hass: HomeAssistant, call: ServiceCall) -> list[KioskDevice]:
    hub: KioskHub | None = hass.data.get(DOMAIN)
    if hub is None:
        raise HomeAssistantError("HA Kiosk is not set up")
    registry = dr.async_get(hass)
    found: list[KioskDevice] = []
    for ha_device_id in call.data["device_id"]:
        entry = registry.async_get(ha_device_id)
        if entry is None:
            continue
        for domain, ident in entry.identifiers:
            if domain == DOMAIN and ident in hub.devices:
                found.append(hub.devices[ident])
    if not found:
        raise HomeAssistantError("Geen HA Kiosk-tablet gevonden voor dit toestel")
    return found


def _register_services(hass: HomeAssistant) -> None:
    device_ids = vol.All(cv.ensure_list, [cv.string])

    async def speak(call: ServiceCall) -> None:
        for dev in _devices_for_call(hass, call):
            await dev.async_send_command("speak", text=call.data["message"])

    async def load_url(call: ServiceCall) -> None:
        for dev in _devices_for_call(hass, call):
            await dev.async_send_command("load_url", url=call.data["url"])

    async def screen(call: ServiceCall) -> None:
        for dev in _devices_for_call(hass, call):
            await dev.async_send_command("screen_on" if call.data["on"] else "screen_off")

    hass.services.async_register(
        DOMAIN,
        "speak",
        speak,
        schema=vol.Schema({vol.Required("device_id"): device_ids, vol.Required("message"): cv.string}),
    )
    hass.services.async_register(
        DOMAIN,
        "load_url",
        load_url,
        schema=vol.Schema({vol.Required("device_id"): device_ids, vol.Required("url"): cv.string}),
    )
    hass.services.async_register(
        DOMAIN,
        "set_screen",
        screen,
        schema=vol.Schema({vol.Required("device_id"): device_ids, vol.Required("on"): cv.boolean}),
    )


# ---- websocket commands for the panel ----------------------------------------


def _device_url(hass: HomeAssistant) -> str | None:
    """An address tablets on the LAN can reach: HA's internal URL unless it is an mDNS ".local"
    name (Android often cannot resolve those), else HA's local IP address."""
    from urllib.parse import urlparse  # noqa: PLC0415

    internal = hass.config.internal_url
    if internal and not (urlparse(internal).hostname or "").endswith(".local"):
        return internal.rstrip("/")
    api = hass.config.api
    if api is None or not api.local_ip:
        return None
    scheme = "https" if api.use_ssl else "http"
    return f"{scheme}://{api.local_ip}:{api.port}"


def _qr_svg(data: str) -> str:
    import segno  # noqa: PLC0415 - only needed by the panel

    # omitsize: a viewBox instead of a fixed size, so CSS scales the code instead of cropping it.
    return segno.make(data, error="m").svg_inline(scale=6, border=4, omitsize=True, light="#fff")


@websocket_api.require_admin
@websocket_api.websocket_command(
    {vol.Required("type"): "ha_kiosk/info", vol.Optional("download_url"): str}
)
@websocket_api.async_response
async def ws_info(
    hass: HomeAssistant, connection: websocket_api.ActiveConnection, msg: dict[str, Any]
) -> None:
    hub: KioskHub | None = hass.data.get(DOMAIN)
    if hub is None:
        connection.send_error(msg["id"], "not_loaded", "HA Kiosk is not set up")
        return
    apk = await hass.async_add_executor_job(read_apk_info)
    qr = None
    if msg.get("download_url"):
        qr = await hass.async_add_executor_job(_qr_svg, msg["download_url"])
    connection.send_result(
        msg["id"],
        {
            "apk": apk,
            "qr_svg": qr,
            "device_url": _device_url(hass),
            # Version running now vs. the files on disk: different after a HACS update until HA
            # is restarted (the panel then asks for a restart).
            "running_version": getattr(hub, "running_version", None),
            "installed_version": await hass.async_add_executor_job(_manifest_version),
            "devices": [
                {
                    "device_id": d.device_id,
                    "name": d.name,
                    "model": d.model,
                    "connected": d.connected,
                    "app_version": d.state.get("app_version"),
                    "battery": d.state.get("battery"),
                    "settings": d.settings,
                    "options": d.options,
                    "duplicate_of": _duplicate_of(hub, d),
                    "state": {
                        k: d.state.get(k)
                        for k in (
                            "screen_on", "screensaver_on", "dimmed", "brightness", "wake_reason",
                            "seconds_until_screen_off", "seconds_until_screensaver",
                            "autostart_ok", "autostart", "device_owner", "url",
                            "update_status", "install_allowed", "silent_update", "silent_update_reason",
                            "version_code", "pin_custom",
                        )
                    },
                }
                for d in hub.devices.values()
            ],
        },
    )


@websocket_api.require_admin
@websocket_api.websocket_command(
    {vol.Required("type"): "ha_kiosk/pairing_code", vol.Optional("ha_url"): str}
)
@websocket_api.async_response
async def ws_pairing_code(
    hass: HomeAssistant, connection: websocket_api.ActiveConnection, msg: dict[str, Any]
) -> None:
    hub: KioskHub | None = hass.data.get(DOMAIN)
    if hub is None:
        connection.send_error(msg["id"], "not_loaded", "HA Kiosk is not set up")
        return
    code, expires = hub.create_pairing_code()
    result: dict[str, Any] = {"code": code, "expires": expires}
    if msg.get("ha_url"):
        from urllib.parse import urlencode  # noqa: PLC0415

        link = "hakiosk://pair?" + urlencode({"url": msg["ha_url"], "code": code})
        result["link"] = link
        result["qr_svg"] = await hass.async_add_executor_job(_qr_svg, link)
    connection.send_result(msg["id"], result)


# --- Install on a device through the Home Assistant Companion app -------------------------

INVITE_TTL = 24 * 3600  # an invite's pairing code stays valid for a day


def _companion_devices(hass: HomeAssistant) -> list[dict[str, Any]]:
    """Android phones/tablets with the Companion app, and whether HA Kiosk is already paired there."""
    from homeassistant.util import slugify  # noqa: PLC0415

    hub: KioskHub | None = hass.data.get(DOMAIN)
    paired = {d.name.lower() for d in hub.devices.values()} if hub else set()
    paired |= {f"{d.model}".lower() for d in hub.devices.values() if d.model} if hub else set()
    result = []
    for entry in hass.config_entries.async_entries("mobile_app"):
        data = entry.data
        if str(data.get("os_name", "")).lower() != "android":
            continue
        name = data.get("device_name") or entry.title
        service = f"mobile_app_{slugify(name)}"
        if not hass.services.has_service("notify", service):
            continue
        model = " ".join(x for x in (data.get("manufacturer"), data.get("model")) if x)
        result.append({
            "name": name,
            "model": model,
            "notify_service": service,
            "paired": name.lower() in paired or model.lower() in paired,
        })
    return sorted(result, key=lambda d: d["name"].lower())


@websocket_api.require_admin
@websocket_api.websocket_command({vol.Required("type"): "ha_kiosk/companion_devices"})
@callback
def ws_companion_devices(
    hass: HomeAssistant, connection: websocket_api.ActiveConnection, msg: dict[str, Any]
) -> None:
    connection.send_result(msg["id"], {"devices": _companion_devices(hass)})


def _intent_link(url: str, package: str | None = None) -> str:
    """An Android intent: URI the Companion app opens with startActivity (not in its own web view)."""
    scheme, rest = url.split("://", 1)
    pkg = f"package={package};" if package else ""
    return f"intent://{rest}#Intent;scheme={scheme};action=android.intent.action.VIEW;{pkg}end"


@websocket_api.require_admin
@websocket_api.websocket_command(
    {
        vol.Required("type"): "ha_kiosk/invite",
        vol.Required("notify_service"): cv.string,
        vol.Required("ha_url"): vol.Match(r"^https?://[^\s#;]+$"),
    }
)
@websocket_api.async_response
async def ws_invite(
    hass: HomeAssistant, connection: websocket_api.ActiveConnection, msg: dict[str, Any]
) -> None:
    """Send a notification to a Companion-app device: install HA Kiosk, then pair it in one tap."""
    from urllib.parse import urlencode  # noqa: PLC0415

    hub: KioskHub | None = hass.data.get(DOMAIN)
    target = next((d for d in _companion_devices(hass) if d["notify_service"] == msg["notify_service"]), None)
    apk = await hass.async_add_executor_job(read_apk_info)
    if hub is None or target is None or apk is None:
        connection.send_error(msg["id"], "not_found", "Toestel of APK niet gevonden")
        return
    base = msg["ha_url"].rstrip("/")
    code, expires = hub.create_pairing_code(INVITE_TTL)
    apk_url = f"{base}/api/ha_kiosk/download/{apk['filename']}"
    pair_url = "hakiosk://pair?" + urlencode({"url": base, "code": code, "name": target["name"]})
    await hass.services.async_call(
        "notify",
        target["notify_service"],
        {
            "title": "HA Kiosk installeren",
            "message": (
                "1. Tik op Installeren: de app wordt gedownload. Open de download en installeer. "
                "2. Tik daarna op Koppelen: de app verbindt vanzelf met Home Assistant."
            ),
            "data": {
                "tag": "ha_kiosk_install",
                "sticky": "true",
                "persistent": True,
                "importance": "high",
                "clickAction": _intent_link(apk_url),
                "actions": [
                    {"action": "URI", "title": "Installeren", "uri": _intent_link(apk_url)},
                    {"action": "URI", "title": "Koppelen", "uri": _intent_link(pair_url, "io.hakiosk.app")},
                ],
            },
        },
        blocking=True,
    )
    connection.send_result(msg["id"], {"code": code, "expires": expires})


# Commands the panel uses to manage one tablet. Only commands from this list are allowed.
PANEL_COMMANDS = {
    "screen_on", "screen_off", "screensaver_on", "screensaver_off", "reload", "load_start_url",
    "restart_app", "clear_cache", "to_foreground", "open_settings", "trigger_motion", "install_update",
}


def _device(hass: HomeAssistant, connection, msg) -> KioskDevice | None:
    hub: KioskHub | None = hass.data.get(DOMAIN)
    dev = hub.devices.get(msg["device_id"]) if hub else None
    if dev is None:
        connection.send_error(msg["id"], "not_found", "Tablet niet gevonden")
    elif not dev.connected:
        connection.send_error(msg["id"], "offline", f"{dev.name} is offline")
        return None
    return dev


@websocket_api.require_admin
@websocket_api.websocket_command(
    {
        vol.Required("type"): "ha_kiosk/set_config",
        vol.Required("device_id"): str,
        vol.Required("settings"): dict,
    }
)
@websocket_api.async_response
async def ws_set_config(
    hass: HomeAssistant, connection: websocket_api.ActiveConnection, msg: dict[str, Any]
) -> None:
    dev = _device(hass, connection, msg)
    if dev is None:
        return
    if "brightness" in msg["settings"]:  # a live value, not a stored setting
        await dev.async_send_command("brightness", value=int(msg["settings"].pop("brightness")))
    if msg["settings"]:
        await dev.async_set_config(**msg["settings"])
    connection.send_result(msg["id"])


@websocket_api.require_admin
@websocket_api.websocket_command(
    {
        vol.Required("type"): "ha_kiosk/command",
        vol.Required("device_id"): str,
        vol.Required("command"): vol.In(sorted(PANEL_COMMANDS)),
    }
)
@websocket_api.async_response
async def ws_command(
    hass: HomeAssistant, connection: websocket_api.ActiveConnection, msg: dict[str, Any]
) -> None:
    dev = _device(hass, connection, msg)
    if dev is None:
        return
    await dev.async_send_command(msg["command"])
    connection.send_result(msg["id"])


@websocket_api.require_admin
@websocket_api.websocket_command(
    {
        vol.Required("type"): "ha_kiosk/set_options",
        vol.Required("device_id"): str,
        vol.Optional("charger_entity"): vol.Any("", cv.entity_domain(["switch", "light", "input_boolean"])),
        vol.Optional("charge_min"): vol.All(int, vol.Range(min=5, max=95)),
        vol.Optional("charge_max"): vol.All(int, vol.Range(min=10, max=100)),
    }
)
@websocket_api.async_response
async def ws_set_options(
    hass: HomeAssistant, connection: websocket_api.ActiveConnection, msg: dict[str, Any]
) -> None:
    """HA-side options of a tablet (charger plug and limits); work while it is offline too."""
    hub: KioskHub | None = hass.data.get(DOMAIN)
    dev = hub.devices.get(msg["device_id"]) if hub else None
    if dev is None:
        connection.send_error(msg["id"], "not_found", "Tablet niet gevonden")
        return
    new = {k: msg[k] for k in ("charger_entity", "charge_min", "charge_max") if k in msg}
    lo = new.get("charge_min", dev.options.get("charge_min", 20))
    hi = new.get("charge_max", dev.options.get("charge_max", 80))
    if lo >= hi:
        connection.send_error(msg["id"], "invalid", "Minimum moet lager zijn dan maximum")
        return
    hub.async_set_options(dev, **new)
    connection.send_result(msg["id"])


def _duplicate_of(hub: KioskHub, dev: KioskDevice) -> str | None:
    """Name of a newer pairing of the same tablet, for an offline entry left behind when the app
    was reinstalled: same ANDROID_ID, or (for apps before 1.5.3) same model and online."""
    if dev.connected:
        return None
    for other in hub.devices.values():
        if other is dev:
            continue
        if dev.android_id and other.android_id == dev.android_id:
            return other.name
        if not dev.android_id and other.connected and other.model and other.model == dev.model:
            return other.name
    return None


@websocket_api.require_admin
@websocket_api.websocket_command(
    {vol.Required("type"): "ha_kiosk/remove_device", vol.Required("device_id"): str}
)
@websocket_api.async_response
async def ws_remove_device(
    hass: HomeAssistant, connection: websocket_api.ActiveConnection, msg: dict[str, Any]
) -> None:
    """Remove a tablet: revokes its token and deletes its device and entities in HA."""
    hub: KioskHub | None = hass.data.get(DOMAIN)
    if hub is None or msg["device_id"] not in hub.devices:
        connection.send_error(msg["id"], "not_found", "Onbekende tablet")
        return
    hub.async_remove_device(msg["device_id"])
    reg = dr.async_get(hass)
    if entry := reg.async_get_device(identifiers={(DOMAIN, msg["device_id"])}):
        reg.async_remove_device(entry.id)
    connection.send_result(msg["id"])


def _manifest_version() -> str | None:
    import json  # noqa: PLC0415

    try:
        return json.loads((Path(__file__).parent / "manifest.json").read_text())["version"]
    except (OSError, ValueError, KeyError):
        return None
