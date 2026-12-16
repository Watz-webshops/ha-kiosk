"""App version on the tablet versus the APK bundled with the integration."""

from homeassistant.components.update import UpdateEntity, UpdateEntityFeature
from homeassistant.exceptions import HomeAssistantError

from .entity import KioskEntity, setup_platform_entities
from .hub import read_apk_info


async def async_setup_entry(hass, entry, async_add_entities):
    apk = await hass.async_add_executor_job(read_apk_info)
    latest = apk["version_name"] if apk else None
    setup_platform_entities(
        hass, entry, async_add_entities, lambda d: [AppUpdate(d, "app_update", latest)]
    )


class AppUpdate(KioskEntity, UpdateEntity):
    _attr_supported_features = UpdateEntityFeature.INSTALL | UpdateEntityFeature.PROGRESS
    _attr_title = "HA Kiosk app"

    def __init__(self, device, key, latest):
        super().__init__(device, key)
        self._attr_latest_version = latest

    @property
    def installed_version(self):
        return self.st.get("app_version")

    @property
    def auto_update(self) -> bool:
        return self.device.settings.get("auto_update", True) is not False

    @property
    def _status(self) -> str:
        return self.st.get("update_status") or ""

    @property
    def in_progress(self):
        return self.device.update_busy

    @property
    def release_summary(self):
        status = self._status
        text = STATUS_TEXT.get(status)
        if self.device.update_stuck:
            text = ("Geen reactie van de tablet (bleef op '" + (text or status) + "'). Kijk of de tablet om een "
                    "bevestiging vraagt, of herstart de app op de tablet en druk opnieuw op Installeren.")
        if text is None and status.startswith("failed: "):
            text = "Mislukt: " + status[8:]
        if self.st.get("install_allowed") is False:
            text = (text + " · " if text else "") + "Sta op de tablet 'Onbekende apps installeren' toe voor HA Kiosk"
        return text

    async def async_install(self, version, backup, **kwargs) -> None:
        if not self.device.connected:
            raise HomeAssistantError(f"{self.device.name} is offline")
        if "update_status" in self.st:
            # 1.2.1+: the tablet answers with the result, so errors show in HA.
            await self.device.async_request("install_update", timeout=120)
        else:
            await self.device.async_send_command("install_update")


STATUS_TEXT = {
    "downloading": "Downloaden…",
    "installing": "Installeren…",
    "waiting_for_user": "Bevestig de installatie op de tablet",
    "installed": "Geïnstalleerd",
    "cancelled": "Geannuleerd op de tablet",
}
