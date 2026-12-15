"""Screen orientation lock."""

from homeassistant.components.select import SelectEntity
from homeassistant.const import EntityCategory

from .entity import KioskEntity, setup_platform_entities

OPTIONS = ["auto", "portrait", "landscape", "reverse_portrait", "reverse_landscape"]


async def async_setup_entry(hass, entry, async_add_entities):
    setup_platform_entities(hass, entry, async_add_entities, lambda d: [OrientationSelect(d, "orientation_lock"), ChargeLimitKeySelect(d, "charge_limit_key")])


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


KNOWN_CHARGE_KEYS = ["global:protect_battery"]


class ChargeLimitKeySelect(KioskEntity, SelectEntity):
    """Which system setting holds the device's charge limit ("auto" = let the app detect it)."""

    _attr_entity_category = EntityCategory.CONFIG
    _attr_icon = "mdi:battery-sync-outline"

    @property
    def options(self):
        cl = self.st.get("charge_limit") or {}
        found = list((cl.get("candidates") or {}).keys())
        current = self.cfg.get("charge_limit_key") or ""
        opts = ["auto", *KNOWN_CHARGE_KEYS, *found]
        if current:
            opts.append(current)
        return list(dict.fromkeys(opts))

    @property
    def current_option(self):
        return self.cfg.get("charge_limit_key") or "auto"

    async def async_select_option(self, option: str) -> None:
        await self.device.async_set_config(charge_limit_key="" if option == "auto" else option)
