"""Screen brightness (0-100 %)."""

from homeassistant.components.number import NumberEntity, NumberMode
from homeassistant.const import PERCENTAGE, EntityCategory, UnitOfTime

from .entity import KioskEntity, setup_platform_entities


async def async_setup_entry(hass, entry, async_add_entities):
    setup_platform_entities(hass, entry, async_add_entities, lambda d: [
            Brightness(d, "brightness"),
            SettingNumber(d, "screen_timeout", "mdi:timer-outline", 0, 3600, 5, NumberMode.BOX, UnitOfTime.SECONDS),
            SettingNumber(d, "motion_sensitivity", "mdi:tune", 1, 10, 1, NumberMode.SLIDER, None),
        ])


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


class SettingNumber(KioskEntity, NumberEntity):
    """A numeric app setting (screen timeout, motion sensitivity)."""

    _attr_entity_category = EntityCategory.CONFIG

    def __init__(self, device, key, icon, lo, hi, step, mode, unit):
        super().__init__(device, key)
        self._key = key
        self._attr_icon = icon
        self._attr_native_min_value = lo
        self._attr_native_max_value = hi
        self._attr_native_step = step
        self._attr_mode = mode
        self._attr_native_unit_of_measurement = unit

    @property
    def native_value(self):
        return self.cfg.get(self._key)

    async def async_set_native_value(self, value: float) -> None:
        await self.device.async_set_config(**{self._key: int(value)})
