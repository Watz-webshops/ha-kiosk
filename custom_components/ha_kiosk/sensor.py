"""Sensors: battery, light, page, orientation, memory, storage, wifi, wake reason."""

from datetime import datetime, timezone

from homeassistant.components.sensor import SensorDeviceClass, SensorEntity, SensorStateClass
from homeassistant.const import (
    LIGHT_LUX,
    PERCENTAGE,
    SIGNAL_STRENGTH_DECIBELS_MILLIWATT,
    EntityCategory,
    UnitOfInformation,
    UnitOfTemperature,
)

from .entity import KioskEntity, setup_platform_entities

DIAG = EntityCategory.DIAGNOSTIC


async def async_setup_entry(hass, entry, async_add_entities):
    setup_platform_entities(
        hass,
        entry,
        async_add_entities,
        lambda d: [
            StateSensor(d, "battery", device_class=SensorDeviceClass.BATTERY, unit=PERCENTAGE),
            StateSensor(d, "light", device_class=SensorDeviceClass.ILLUMINANCE, unit=LIGHT_LUX),
            StateSensor(d, "battery_temperature", device_class=SensorDeviceClass.TEMPERATURE,
                        unit=UnitOfTemperature.CELSIUS, category=DIAG),
            StateSensor(d, "url", icon="mdi:web", category=DIAG, measurement=False),
            StateSensor(d, "orientation", icon="mdi:screen-rotation", unit="°", category=DIAG),
            StateSensor(d, "memory_free_mb", device_class=SensorDeviceClass.DATA_SIZE,
                        unit=UnitOfInformation.MEGABYTES, category=DIAG),
            StateSensor(d, "memory_total_mb", device_class=SensorDeviceClass.DATA_SIZE,
                        unit=UnitOfInformation.MEGABYTES, category=DIAG),
            StateSensor(d, "storage_free_mb", device_class=SensorDeviceClass.DATA_SIZE,
                        unit=UnitOfInformation.MEGABYTES, category=DIAG),
            StateSensor(d, "storage_total_mb", device_class=SensorDeviceClass.DATA_SIZE,
                        unit=UnitOfInformation.MEGABYTES, category=DIAG),
            StateSensor(d, "wifi_rssi", device_class=SensorDeviceClass.SIGNAL_STRENGTH,
                        unit=SIGNAL_STRENGTH_DECIBELS_MILLIWATT, category=DIAG),
            WakeReasonSensor(d, "wake_reason"),
            LastReopenSensor(d, "last_reopen"),
        ],
    )


class StateSensor(KioskEntity, SensorEntity):
    """A value straight from the tablet's state."""

    def __init__(self, device, key, device_class=None, unit=None, icon=None, category=None, measurement=True):
        super().__init__(device, key)
        self._key = key
        self._attr_device_class = device_class
        self._attr_native_unit_of_measurement = unit
        self._attr_icon = icon
        self._attr_entity_category = category
        if measurement and (unit or device_class):
            self._attr_state_class = SensorStateClass.MEASUREMENT

    @property
    def native_value(self):
        value = self.st.get(self._key)
        if self._key == "url" and isinstance(value, str):
            return value[:255]
        return value


class WakeReasonSensor(KioskEntity, SensorEntity):
    """What last kept the screen awake: touch, motion, ha or start."""

    _attr_icon = "mdi:gesture-tap"
    _attr_entity_category = DIAG
    _attr_device_class = SensorDeviceClass.ENUM
    _attr_options = ["touch", "motion", "ha", "start"]

    @property
    def native_value(self):
        value = self.st.get("wake_reason")
        return value if value in self._attr_options else None

    @property
    def extra_state_attributes(self):
        ts = self.st.get("wake_time")
        return {
            "since": datetime.fromtimestamp(ts, timezone.utc).isoformat() if ts else None,
            "seconds_until_screensaver": self.st.get("seconds_until_screensaver"),
            "seconds_until_screen_off": self.st.get("seconds_until_screen_off"),
        }


class LastReopenSensor(KioskEntity, SensorEntity):
    """When the app last reopened itself after it was closed ("reopen after closing")."""

    _attr_device_class = SensorDeviceClass.TIMESTAMP
    _attr_icon = "mdi:restore"
    _attr_entity_category = DIAG

    @property
    def native_value(self):
        ts = self.st.get("last_reopen")
        return datetime.fromtimestamp(ts, tz=timezone.utc) if ts else None
