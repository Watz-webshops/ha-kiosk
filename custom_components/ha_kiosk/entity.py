"""Base entity for a paired kiosk tablet."""

from __future__ import annotations

from collections.abc import Callable

from homeassistant.config_entries import ConfigEntry
from homeassistant.core import HomeAssistant, callback
from homeassistant.helpers.device_registry import DeviceInfo
from homeassistant.helpers.dispatcher import async_dispatcher_connect
from homeassistant.helpers.entity import Entity

from .const import DOMAIN, SIGNAL_NEW_DEVICE
from .hub import KioskDevice, KioskHub


class KioskEntity(Entity):
    _attr_has_entity_name = True
    _attr_should_poll = False

    def __init__(self, device: KioskDevice, key: str) -> None:
        self.device = device
        self._attr_unique_id = f"{device.device_id}_{key}"
        self._attr_translation_key = key

    @property
    def device_info(self) -> DeviceInfo:
        return DeviceInfo(
            identifiers={(DOMAIN, self.device.device_id)},
            name=self.device.name,
            manufacturer="HA Kiosk",
            model=self.device.model or "Android tablet",
            sw_version=self.device.state.get("app_version"),
        )

    @property
    def available(self) -> bool:
        return self.device.connected and self.device.device_id in self.device.hub.devices

    @property
    def st(self) -> dict:
        return self.device.state

    @property
    def cfg(self) -> dict:
        return self.device.settings

    async def async_added_to_hass(self) -> None:
        self.async_on_remove(
            async_dispatcher_connect(self.hass, self.device.signal, self.async_write_ha_state)
        )


def setup_platform_entities(
    hass: HomeAssistant,
    entry: ConfigEntry,
    async_add_entities: Callable,
    factory: Callable[[KioskDevice], list[Entity]],
) -> None:
    """Add entities for every known tablet, and for tablets paired later."""
    hub: KioskHub = hass.data[DOMAIN]

    @callback
    def add(device: KioskDevice) -> None:
        async_add_entities(factory(device))

    for dev in hub.devices.values():
        add(dev)
    entry.async_on_unload(async_dispatcher_connect(hass, SIGNAL_NEW_DEVICE, add))
