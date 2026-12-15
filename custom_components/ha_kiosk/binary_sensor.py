"""Motion (front camera) and charging."""

from homeassistant.components.binary_sensor import BinarySensorDeviceClass, BinarySensorEntity

from .entity import KioskEntity, setup_platform_entities


async def async_setup_entry(hass, entry, async_add_entities):
    setup_platform_entities(
        hass,
        entry,
        async_add_entities,
        lambda d: [
            StateBinarySensor(d, "motion", BinarySensorDeviceClass.MOTION),
            StateBinarySensor(d, "charging", BinarySensorDeviceClass.BATTERY_CHARGING),
        ],
    )


class StateBinarySensor(KioskEntity, BinarySensorEntity):
    def __init__(self, device, key, device_class):
        super().__init__(device, key)
        self._key = key
        self._attr_device_class = device_class

    @property
    def is_on(self):
        value = self.st.get(self._key)
        return None if value is None else bool(value)
