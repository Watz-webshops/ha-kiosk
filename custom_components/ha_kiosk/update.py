"""App version on the tablet versus the APK bundled with the integration."""

from homeassistant.components.update import UpdateEntity, UpdateEntityFeature

from .entity import KioskEntity, setup_platform_entities
from .hub import read_apk_info


async def async_setup_entry(hass, entry, async_add_entities):
    apk = await hass.async_add_executor_job(read_apk_info)
    latest = apk["version_name"] if apk else None
    setup_platform_entities(
        hass, entry, async_add_entities, lambda d: [AppUpdate(d, "app_update", latest)]
    )


class AppUpdate(KioskEntity, UpdateEntity):
    _attr_supported_features = UpdateEntityFeature.INSTALL
    _attr_title = "HA Kiosk app"

    def __init__(self, device, key, latest):
        super().__init__(device, key)
        self._attr_latest_version = latest

    @property
    def installed_version(self):
        return self.st.get("app_version")

    async def async_install(self, version, backup, **kwargs) -> None:
        await self.device.async_send_command("install_update")
