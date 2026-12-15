"""Text settings: dashboard to show, and the PIN of the settings menu on the tablet."""

from homeassistant.components.text import TextEntity, TextMode
from homeassistant.const import EntityCategory

from .entity import KioskEntity, setup_platform_entities


async def async_setup_entry(hass, entry, async_add_entities):
    setup_platform_entities(
        hass, entry, async_add_entities, lambda d: [DashboardText(d, "dashboard_path"), PinText(d, "pin"), ChargerText(d, "charger_entity"),
        ChargeValueText(d, "charge_limit_on"), ChargeValueText(d, "charge_limit_off")]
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


class ChargerText(KioskEntity, TextEntity):
    """Entity id of the smart plug (switch, light, input_boolean) that powers the charger."""

    _attr_entity_category = EntityCategory.CONFIG
    _attr_icon = "mdi:power-socket-eu"
    _attr_native_min = 0
    _attr_native_max = 255
    _attr_pattern = r"^$|^(switch|light|input_boolean)\.[a-z0-9_]+$"

    @property
    def available(self):
        return self.device.device_id in self.device.hub.devices

    @property
    def native_value(self):
        return self.device.options.get("charger_entity") or ""

    async def async_set_value(self, value: str) -> None:
        self.device.hub.async_set_options(self.device, charger_entity=value.strip())


class ChargeValueText(KioskEntity, TextEntity):
    """Value written to the charge-limit setting for on/off; empty = the default (1 / 0)."""

    _attr_entity_category = EntityCategory.CONFIG
    _attr_entity_registry_enabled_default = False
    _attr_icon = "mdi:battery-sync-outline"
    _attr_native_min = 0
    _attr_native_max = 32

    def __init__(self, device, key):
        super().__init__(device, key)
        self._key = key

    @property
    def native_value(self):
        return self.cfg.get(self._key) or ""

    async def async_set_value(self, value: str) -> None:
        await self.device.async_set_config(**{self._key: value.strip()})
