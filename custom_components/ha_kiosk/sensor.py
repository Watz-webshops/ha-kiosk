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
            ChargeLimitStatusSensor(d, "charge_limit_status"),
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


ADB_GRANT = "adb shell pm grant io.hakiosk.app android.permission.WRITE_SECURE_SETTINGS"


class ChargeLimitStatusSensor(KioskEntity, SensorEntity):
    """Whether the app can manage the device's own charge limit, and the settings it found."""

    _attr_icon = "mdi:battery-sync"
    _attr_entity_category = DIAG
    _attr_device_class = SensorDeviceClass.ENUM
    _attr_options = ["ok", "no_permission", "no_setting", "write_failed"]

    @property
    def native_value(self):
        cl = self.st.get("charge_limit")
        if not isinstance(cl, dict):
            return None
        if cl.get("error") in self._attr_options:
            return cl["error"]
        if not cl.get("key"):
            return "no_setting"
        if not cl.get("writable"):
            return "no_permission"
        return "ok"

    @property
    def extra_state_attributes(self):
        cl = self.st.get("charge_limit") or {}
        return {
            "description": cl.get("description"),
            "limit_percent": cl.get("limit_percent"),
            "observed_stop_percent": cl.get("observed_stop"),
            "observed_at": datetime.fromtimestamp(cl["observed_at"], timezone.utc).isoformat() if cl.get("observed_at") else None,
            "setting": cl.get("key"),
            "value": cl.get("value"),
            "found_settings": cl.get("candidates") or {},
            "grant_command": ADB_GRANT,
        }
