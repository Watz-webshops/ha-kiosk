"""Screen orientation lock."""

from homeassistant.components.select import SelectEntity
from homeassistant.const import EntityCategory

from .entity import KioskEntity, setup_platform_entities

OPTIONS = ["auto", "portrait", "landscape", "reverse_portrait", "reverse_landscape"]


async def async_setup_entry(hass, entry, async_add_entities):
    setup_platform_entities(hass, entry, async_add_entities, lambda d: [OrientationSelect(d, "orientation_lock")])


class OrientationSelect(KioskEntity, SelectEntity):
    _attr_entity_category = EntityCategory.CONFIG
    _attr_icon = "mdi:phone-rotate-landscape"
    _attr_options = OPTIONS

    @property
    def current_option(self):
        value = self.cfg.get("orientation")
        return value if value in OPTIONS else None

    async def async_select_option(self, option: str) -> None:
        await self.device.async_set_config(orientation=option)

