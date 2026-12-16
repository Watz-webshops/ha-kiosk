"""HTTP endpoints: APK download, version info, pairing, device websocket."""

from __future__ import annotations

from aiohttp import web

from homeassistant.components.http import HomeAssistantView
from homeassistant.helpers.http import KEY_HASS

from .const import DOMAIN
from .hub import APK_DIR, KioskHub, read_apk_info


def _hub(request: web.Request) -> KioskHub | None:
    return request.app[KEY_HASS].data.get(DOMAIN)


class ApkDownloadView(HomeAssistantView):
    """Serve the bundled APK. Public on purpose: Android's download manager
    fetches it outside the logged-in WebView session, and it holds no secrets."""

    url = "/api/ha_kiosk/download/{filename}"
    extra_urls = ["/api/ha_kiosk/download"]
    name = "api:ha_kiosk:download"
    requires_auth = False

    async def get(self, request: web.Request, filename: str | None = None) -> web.StreamResponse:
        if _hub(request) is None:
            return web.Response(status=404)
        info = await request.app[KEY_HASS].async_add_executor_job(read_apk_info)
        if info is None:
            return web.Response(status=404, text="No APK bundled with the integration")
        if filename != info["filename"]:
            raise web.HTTPFound(f"/api/ha_kiosk/download/{info['filename']}")
        return web.FileResponse(
            APK_DIR / "ha-kiosk.apk",
            headers={
                "Content-Type": "application/vnd.android.package-archive",
                "Content-Disposition": f'attachment; filename="{info["filename"]}"',
                "Cache-Control": "no-cache",
            },
        )


class ApkVersionView(HomeAssistantView):
    """Version of the bundled APK; the app polls this to update itself."""

    url = "/api/ha_kiosk/version"
    name = "api:ha_kiosk:version"
    requires_auth = False

    async def get(self, request: web.Request) -> web.Response:
        if _hub(request) is None:
            return web.Response(status=404)
        info = await request.app[KEY_HASS].async_add_executor_job(read_apk_info)
        if info is None:
            return web.Response(status=404)
        return self.json({**info, "download_path": f"/api/ha_kiosk/download/{info['filename']}"})


class PairView(HomeAssistantView):
    """Exchange a pairing code (shown in the admin panel) for a device token."""

    url = "/api/ha_kiosk/pair"
    name = "api:ha_kiosk:pair"
    requires_auth = False

    async def post(self, request: web.Request) -> web.Response:
        hub = _hub(request)
        if hub is None:
            return web.Response(status=404)
        try:
            body = await request.json()
        except ValueError:
            return self.json_message("Invalid JSON", 400)
        code = str(body.get("code", "")).strip()
        device_id = str(body.get("device_id", "")).strip()
        if not code or not device_id or len(device_id) > 64:
            return self.json_message("code and device_id are required", 400)
        paired = hub.async_pair(
            code, device_id, str(body.get("name", ""))[:64], str(body.get("model", ""))[:64],
            str(body.get("android_id", ""))[:64],
        )
        if paired is None:
            return self.json_message("Ongeldige of verlopen koppelcode", 403)
        token, device_id = paired
        from homeassistant.helpers import instance_id  # noqa: PLC0415

        ha_uuid = await instance_id.async_get(request.app[KEY_HASS])
        return self.json({"token": token, "device_id": device_id, "ha_uuid": ha_uuid})


class DeviceWebSocketView(HomeAssistantView):
    """Live connection with a paired tablet (state in, commands out)."""

    url = "/api/ha_kiosk/ws"
    name = "api:ha_kiosk:ws"
    requires_auth = False  # authenticated with the device token in the first frame

    async def get(self, request: web.Request) -> web.StreamResponse:
        hub = _hub(request)
        if hub is None:
            return web.Response(status=404)
        return await hub.async_handle_ws(request)


class AuthTokenView(HomeAssistantView):
    """Access token for the tablet's dashboard, so it never shows a login screen. The tablet
    proves itself with its device token (Authorization: Bearer <token>, body {device_id})."""

    url = "/api/ha_kiosk/auth_token"
    name = "api:ha_kiosk:auth_token"
    requires_auth = False

    async def post(self, request: web.Request) -> web.Response:
        hub = _hub(request)
        if hub is None:
            return web.Response(status=404)
        try:
            body = await request.json()
        except ValueError:
            return self.json_message("Invalid JSON", 400)
        header = request.headers.get("Authorization", "")
        token = header[7:] if header.startswith("Bearer ") else ""
        dev = hub.authenticate(str(body.get("device_id", "")), token) if token else None
        if dev is None:
            return self.json_message("Unknown tablet", 401)
        try:
            access, expires_in = await hub.async_access_token(dev, request.remote)
        except PermissionError as err:
            return self.json_message(str(err), 403)
        return self.json({"access_token": access, "expires_in": expires_in})
