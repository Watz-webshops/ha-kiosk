"""Screen on/off."""

from homeassistant.components.switch import SwitchEntity
from homeassistant.const import EntityCategory

from .entity import KioskEntity, setup_platform_entities


async def async_setup_entry(hass, entry, async_add_entities):
    setup_platform_entities(hass, entry, async_add_entities, lambda d: [ScreenSwitch(d, "screen"), SettingSwitch(d, "motion_enabled", "mdi:motion-sensor"), SettingSwitch(d, "kiosk_lock", "mdi:lock")])


class ScreenSwitch(KioskEntity, SwitchEntity):
    _attr_icon = "mdi:tablet"

    @property
    def is_on(self):
        return self.st.get("screen_on")

    async def async_turn_on(self, **kwargs):
        await self.device.async_send_command("screen_on")

    async def async_turn_off(self, **kwargs):
        await self.device.async_send_command("screen_off")


class SettingSwitch(KioskEntity, SwitchEntity):
    """A boolean app setting (motion detection, kiosk lock)."""

    _attr_entity_category = EntityCategory.CONFIG

    def __init__(self, device, key, icon):
        super().__init__(device, key)
        self._key = key
        self._attr_icon = icon

    @property
    def is_on(self):
        return self.cfg.get(self._key)

    async def async_turn_on(self, **kwargs):
        await self.device.async_set_config(**{self._key: True})

    async def async_turn_off(self, **kwargs):
        await self.device.async_set_config(**{self._key: False})
