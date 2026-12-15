"""Screen on/off."""

from homeassistant.components.switch import SwitchEntity

from .entity import KioskEntity, setup_platform_entities


async def async_setup_entry(hass, entry, async_add_entities):
    setup_platform_entities(hass, entry, async_add_entities, lambda d: [ScreenSwitch(d, "screen")])


class ScreenSwitch(KioskEntity, SwitchEntity):
    _attr_icon = "mdi:tablet"

    @property
    def is_on(self):
        return self.st.get("screen_on")

    async def async_turn_on(self, **kwargs):
        await self.device.async_send_command("screen_on")

    async def async_turn_off(self, **kwargs):
        await self.device.async_send_command("screen_off")
