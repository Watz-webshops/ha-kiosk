"""Screen, screensaver, and boolean app settings."""

from homeassistant.components.switch import SwitchEntity
from homeassistant.const import EntityCategory

from .entity import KioskEntity, setup_platform_entities


async def async_setup_entry(hass, entry, async_add_entities):
    setup_platform_entities(
        hass,
        entry,
        async_add_entities,
        lambda d: [
            ScreenSwitch(d, "screen"),
            ScreensaverSwitch(d, "screensaver"),
            SettingSwitch(d, "motion_enabled", "mdi:motion-sensor"),
            SettingSwitch(d, "kiosk_lock", "mdi:lock"),
            SettingSwitch(d, "maintenance", "mdi:wrench"),
            AutoUpdateSwitch(d, "auto_update", "mdi:update"),
            DeviceChargeLimitSwitch(d, "device_charge_limit"),
        ],
    )


class ScreenSwitch(KioskEntity, SwitchEntity):
    _attr_icon = "mdi:tablet"

    @property
    def is_on(self):
        return self.st.get("screen_on")

    @property
    def extra_state_attributes(self):
        return {"seconds_until_screen_off": self.st.get("seconds_until_screen_off")}

    async def async_turn_on(self, **kwargs):
        await self.device.async_send_command("screen_on")

    async def async_turn_off(self, **kwargs):
        await self.device.async_send_command("screen_off")


class ScreensaverSwitch(KioskEntity, SwitchEntity):
    _attr_icon = "mdi:clock-outline"

    @property
    def is_on(self):
        return self.st.get("screensaver_on")

    @property
    def extra_state_attributes(self):
        return {"seconds_until_screensaver": self.st.get("seconds_until_screensaver")}

    async def async_turn_on(self, **kwargs):
        await self.device.async_send_command("screensaver_on")

    async def async_turn_off(self, **kwargs):
        await self.device.async_send_command("screensaver_off")


class SettingSwitch(KioskEntity, SwitchEntity):
    """A boolean app setting (motion detection, kiosk lock, maintenance)."""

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


class DeviceChargeLimitSwitch(KioskEntity, SwitchEntity):
    """The device's own charge limit (e.g. Samsung "Protect battery"), via a system setting.

    Needs a one-time adb grant of WRITE_SECURE_SETTINGS on the tablet."""

    _attr_icon = "mdi:battery-heart-variant"

    @property
    def _cl(self) -> dict:
        return self.st.get("charge_limit") or {}

    @property
    def available(self):
        return super().available and bool(self._cl.get("key")) and bool(self._cl.get("writable"))

    @property
    def is_on(self):
        active = self._cl.get("active")
        if active is not None:
            return active
        wanted = self.cfg.get("device_charge_limit")
        return {"on": True, "off": False}.get(wanted)

    @property
    def extra_state_attributes(self):
        cl = self._cl
        attrs = {k: cl.get(k) for k in ("description", "key", "value", "on_value", "off_value", "error")}
        attrs["observed_stop_percent"] = cl.get("observed_stop")
        return attrs

    async def async_turn_on(self, **kwargs):
        await self.device.async_set_config(device_charge_limit="on")

    async def async_turn_off(self, **kwargs):
        await self.device.async_set_config(device_charge_limit="off")


class AutoUpdateSwitch(SettingSwitch):
    """HA installs a newer app on the tablet by itself (default on; also for older apps)."""

    @property
    def is_on(self):
        return self.cfg.get("auto_update", True)
