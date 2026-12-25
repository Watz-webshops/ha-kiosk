"""Brightness and numeric app settings."""

from homeassistant.components.number import NumberEntity, NumberMode
from homeassistant.const import PERCENTAGE, EntityCategory, UnitOfTime

from .entity import KioskEntity, setup_platform_entities


async def async_setup_entry(hass, entry, async_add_entities):
    setup_platform_entities(
        hass,
        entry,
        async_add_entities,
        lambda d: [
            Brightness(d, "brightness"),
            SettingNumber(d, "screen_timeout", "mdi:timer-outline", 0, 86400, 5, NumberMode.BOX, UnitOfTime.SECONDS),
            SettingNumber(d, "screensaver_timeout", "mdi:timer-sand", 0, 86400, 5, NumberMode.BOX, UnitOfTime.SECONDS),
            SettingNumber(d, "dim_after", "mdi:brightness-5", 0, 86400, 5, NumberMode.BOX, UnitOfTime.SECONDS),
            SettingNumber(d, "dim_brightness", "mdi:brightness-4", 0, 100, 1, NumberMode.SLIDER, PERCENTAGE),
            SettingNumber(d, "screensaver_brightness", "mdi:brightness-4", 0, 100, 1, NumberMode.SLIDER, PERCENTAGE),
            SettingNumber(d, "zoom", "mdi:magnify", 50, 150, 5, NumberMode.SLIDER, PERCENTAGE),
            SettingNumber(d, "layout_width", "mdi:magnify-minus-outline", 0, 3840, 10, NumberMode.BOX, "px"),
            SettingNumber(d, "reopen_after", "mdi:restore", 0, 3600, 5, NumberMode.BOX, UnitOfTime.SECONDS),
            SettingNumber(d, "motion_sensitivity", "mdi:tune", 1, 10, 1, NumberMode.SLIDER, None),
            ChargeLimit(d, "charge_min", "mdi:battery-20"),
            ChargeLimit(d, "charge_max", "mdi:battery-80"),
        ],
    )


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
    """A numeric app setting."""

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


class ChargeLimit(KioskEntity, NumberEntity):
    """Battery limit for the charger plug. Stored in HA, so it works with any app version."""

    _attr_entity_category = EntityCategory.CONFIG
    _attr_native_min_value = 5
    _attr_native_max_value = 100
    _attr_native_step = 5
    _attr_native_unit_of_measurement = PERCENTAGE
    _attr_mode = NumberMode.BOX

    def __init__(self, device, key, icon):
        super().__init__(device, key)
        self._key = key
        self._attr_icon = icon

    @property
    def available(self):
        return self.device.device_id in self.device.hub.devices  # also while the tablet is offline

    @property
    def native_value(self):
        return self.device.options.get(self._key)

    async def async_set_native_value(self, value: float) -> None:
        from homeassistant.exceptions import ServiceValidationError  # noqa: PLC0415

        lo = self.device.options.get("charge_min", 20)
        hi = self.device.options.get("charge_max", 80)
        if self._key == "charge_min" and value >= hi or self._key == "charge_max" and value <= lo:
            raise ServiceValidationError("Minimum moet lager zijn dan maximum")
        self.device.hub.async_set_options(self.device, **{self._key: int(value)})
