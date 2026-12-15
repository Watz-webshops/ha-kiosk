"""Reload the dashboard."""

from homeassistant.components.button import ButtonEntity

from .entity import KioskEntity, setup_platform_entities


async def async_setup_entry(hass, entry, async_add_entities):
    setup_platform_entities(hass, entry, async_add_entities, lambda d: [ReloadButton(d, "reload")])


class ReloadButton(KioskEntity, ButtonEntity):
    _attr_icon = "mdi:reload"

    async def async_press(self) -> None:
        await self.device.async_send_command("reload")
