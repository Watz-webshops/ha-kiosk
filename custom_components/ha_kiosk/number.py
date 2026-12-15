"""Screen brightness (0-100 %)."""

from homeassistant.components.number import NumberEntity, NumberMode
from homeassistant.const import PERCENTAGE

from .entity import KioskEntity, setup_platform_entities


async def async_setup_entry(hass, entry, async_add_entities):
    setup_platform_entities(hass, entry, async_add_entities, lambda d: [Brightness(d, "brightness")])


class Brightness(KioskEntity, NumberEntity):
    _attr_icon = "mdi:brightness-6"
    _attr_native_min_value = 0
    _attr_native_max_value = 100
    _attr_native_step = 1
    _attr_native_unit_of_measurement = PERCENTAGE
    _attr_mode = NumberMode.SLIDER

    @property
    def native_value(self):
        return self.st.get("brightness")

    async def async_set_native_value(self, value: float) -> None:
        await self.device.async_send_command("brightness", value=int(value))
