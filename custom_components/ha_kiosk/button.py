"""Actions on the tablet."""

from homeassistant.components.button import ButtonDeviceClass, ButtonEntity
from homeassistant.const import EntityCategory

from .entity import KioskEntity, setup_platform_entities

CONFIG = EntityCategory.CONFIG

# key, command, icon, device class, category
BUTTONS = [
    ("reload", "reload", "mdi:reload", None, None),
    ("load_start_url", "load_start_url", "mdi:home", None, CONFIG),
    ("restart_app", "restart_app", "mdi:restart", None, CONFIG),
    ("clear_cache", "clear_cache", "mdi:broom", None, CONFIG),
    ("to_foreground", "to_foreground", "mdi:application-import", None, CONFIG),
    ("to_background", "to_background", "mdi:application-export", None, CONFIG),
    ("trigger_motion", "trigger_motion", "mdi:motion-sensor", None, CONFIG),
    ("open_settings", "open_settings", "mdi:cog", None, CONFIG),
    ("scan_charge_settings", "scan_charge_settings", "mdi:battery-sync", None, EntityCategory.DIAGNOSTIC),
    ("reboot", "reboot", None, ButtonDeviceClass.RESTART, CONFIG),
]


async def async_setup_entry(hass, entry, async_add_entities):
    setup_platform_entities(
        hass, entry, async_add_entities, lambda d: [CommandButton(d, *b) for b in BUTTONS]
    )


class CommandButton(KioskEntity, ButtonEntity):
    def __init__(self, device, key, command, icon, device_class, category):
        super().__init__(device, key)
        self._command = command
        self._attr_icon = icon
        self._attr_device_class = device_class
        self._attr_entity_category = category

    @property
    def available(self):
        # Rebooting needs device owner on the tablet.
        if self._command == "reboot" and not self.st.get("device_owner"):
            return False
        return super().available

    async def async_press(self) -> None:
        await self.device.async_send_command(self._command)
