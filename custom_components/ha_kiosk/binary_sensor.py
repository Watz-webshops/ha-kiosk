"""Motion, charging, power, autostart, device admin, kiosk mode."""

from homeassistant.components.binary_sensor import BinarySensorDeviceClass, BinarySensorEntity
from homeassistant.const import EntityCategory

from .entity import KioskEntity, setup_platform_entities

DIAG = EntityCategory.DIAGNOSTIC


async def async_setup_entry(hass, entry, async_add_entities):
    setup_platform_entities(
        hass,
        entry,
        async_add_entities,
        lambda d: [
            StateBinarySensor(d, "motion", BinarySensorDeviceClass.MOTION),
            StateBinarySensor(d, "charging", BinarySensorDeviceClass.BATTERY_CHARGING),
            StateBinarySensor(d, "plugged", BinarySensorDeviceClass.PLUG, category=DIAG),
            StateBinarySensor(d, "device_admin", None, category=DIAG, icon="mdi:shield-account"),
            StateBinarySensor(d, "lock_task", None, category=DIAG, icon="mdi:lock"),
            AutostartSensor(d, "autostart", BinarySensorDeviceClass.PROBLEM, category=DIAG),
            StateBinarySensor(d, "device_secure", BinarySensorDeviceClass.PROBLEM, category=DIAG, icon="mdi:cellphone-lock"),
            SilentUpdateSensor(d, "silent_update", None, category=DIAG, icon="mdi:update"),
        ],
    )


class StateBinarySensor(KioskEntity, BinarySensorEntity):
    def __init__(self, device, key, device_class, category=None, icon=None):
        super().__init__(device, key)
        self._key = key
        self._attr_device_class = device_class
        self._attr_entity_category = category
        self._attr_icon = icon

    @property
    def is_on(self):
        value = self.st.get(self._key)
        return None if value is None else bool(value)


class AutostartSensor(StateBinarySensor):
    """Problem when the tablet will not open the kiosk by itself after a reboot."""

    @property
    def is_on(self):
        ok = self.st.get("autostart_ok")
        return None if ok is None else not ok

    @property
    def extra_state_attributes(self):
        status = self.st.get("autostart")
        return status if isinstance(status, dict) else None


class SilentUpdateSensor(StateBinarySensor):
    """On when the tablet installs app updates without asking (device owner, or Android 12+ and
    the app installed its previous version itself)."""

    @property
    def extra_state_attributes(self):
        return {"installer": self.st.get("installer"), "reason": self.st.get("silent_update_reason")}
