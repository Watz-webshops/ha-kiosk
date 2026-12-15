"""Text settings: dashboard to show, and the PIN of the settings menu on the tablet."""

from homeassistant.components.text import TextEntity, TextMode
from homeassistant.const import EntityCategory

from .entity import KioskEntity, setup_platform_entities


async def async_setup_entry(hass, entry, async_add_entities):
    setup_platform_entities(
        hass, entry, async_add_entities, lambda d: [DashboardText(d, "dashboard_path"), PinText(d, "pin")]
    )


class DashboardText(KioskEntity, TextEntity):
    _attr_entity_category = EntityCategory.CONFIG
    _attr_icon = "mdi:view-dashboard"
    _attr_native_min = 1
    _attr_native_max = 255

    @property
    def native_value(self):
        return self.cfg.get("dashboard_path")

    async def async_set_value(self, value: str) -> None:
        await self.device.async_set_config(dashboard_path=value.strip())


class PinText(KioskEntity, TextEntity):
    """Write-only: the tablet never reports its PIN back."""

    _attr_entity_category = EntityCategory.CONFIG
    _attr_icon = "mdi:form-textbox-password"
    _attr_mode = TextMode.PASSWORD
    _attr_native_min = 4
    _attr_native_max = 8
    _attr_pattern = r"^[0-9]{4,8}$"

    @property
    def native_value(self):
        return None

    async def async_set_value(self, value: str) -> None:
        await self.device.async_set_config(pin=value)
