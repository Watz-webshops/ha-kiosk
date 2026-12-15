"""Notify entities: message on the screen, and spoken text."""

from homeassistant.components.notify import NotifyEntity

from .entity import KioskEntity, setup_platform_entities


async def async_setup_entry(hass, entry, async_add_entities):
    setup_platform_entities(
        hass, entry, async_add_entities, lambda d: [OverlayNotify(d, "overlay_message"), TtsNotify(d, "tts")]
    )


class OverlayNotify(KioskEntity, NotifyEntity):
    _attr_icon = "mdi:message-text"

    async def async_send_message(self, message: str, title: str | None = None) -> None:
        text = f"{title}\n{message}" if title else message
        await self.device.async_send_command("overlay_message", text=text, duration=15)


class TtsNotify(KioskEntity, NotifyEntity):
    _attr_icon = "mdi:account-voice"

    async def async_send_message(self, message: str, title: str | None = None) -> None:
        await self.device.async_send_command("speak", text=message)
