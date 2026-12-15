"""Screenshot of what the kiosk shows; refreshed every minute while the tablet is online."""

import base64
from datetime import timedelta

from homeassistant.components.image import ImageEntity
from homeassistant.helpers.event import async_track_time_interval
from homeassistant.util import dt as dt_util

from .entity import KioskEntity, setup_platform_entities


async def async_setup_entry(hass, entry, async_add_entities):
    setup_platform_entities(hass, entry, async_add_entities, lambda d: [Screenshot(hass, d, "screenshot")])


class Screenshot(KioskEntity, ImageEntity):
    _attr_content_type = "image/jpeg"

    def __init__(self, hass, device, key):
        KioskEntity.__init__(self, device, key)
        ImageEntity.__init__(self, hass)
        self._attr_image_last_updated = dt_util.utcnow()

    async def async_added_to_hass(self) -> None:
        await super().async_added_to_hass()

        def tick(_now):
            if self.available:
                self._attr_image_last_updated = dt_util.utcnow()
                self.async_write_ha_state()

        self.async_on_remove(async_track_time_interval(self.hass, tick, timedelta(minutes=1)))

    async def async_image(self):
        data = await self.device.async_request("screenshot")
        return base64.b64decode(data)
