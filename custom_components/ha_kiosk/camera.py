"""Front camera snapshot (only while motion detection keeps the camera running)."""

import base64

from homeassistant.components.camera import Camera

from .entity import KioskEntity, setup_platform_entities


async def async_setup_entry(hass, entry, async_add_entities):
    setup_platform_entities(hass, entry, async_add_entities, lambda d: [KioskCamera(d, "camera")])


class KioskCamera(KioskEntity, Camera):
    _attr_name = None  # the device name, like Fully's camera

    def __init__(self, device, key):
        KioskEntity.__init__(self, device, key)
        Camera.__init__(self)
        self._attr_translation_key = None

    @property
    def available(self):
        return super().available and bool(self.st.get("camera_active"))

    async def async_camera_image(self, width=None, height=None):
        data = await self.device.async_request("snapshot")
        return base64.b64decode(data)
