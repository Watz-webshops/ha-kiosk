"""Play audio (also TTS via tts.speak) and set the volume on the tablet."""

from homeassistant.components import media_source
from homeassistant.components.media_player import (
    BrowseMedia,
    MediaPlayerEntity,
    MediaPlayerEntityFeature,
    MediaPlayerState,
    MediaType,
    async_process_play_media_url,
)

from .entity import KioskEntity, setup_platform_entities

STATES = {
    "idle": MediaPlayerState.IDLE,
    "buffering": MediaPlayerState.BUFFERING,
    "playing": MediaPlayerState.PLAYING,
    "paused": MediaPlayerState.PAUSED,
}


async def async_setup_entry(hass, entry, async_add_entities):
    setup_platform_entities(hass, entry, async_add_entities, lambda d: [KioskMediaPlayer(d, "media")])


class KioskMediaPlayer(KioskEntity, MediaPlayerEntity):
    _attr_name = None  # the device name, like Fully's media player
    _attr_supported_features = (
        MediaPlayerEntityFeature.PLAY_MEDIA
        | MediaPlayerEntityFeature.BROWSE_MEDIA
        | MediaPlayerEntityFeature.STOP
        | MediaPlayerEntityFeature.PAUSE
        | MediaPlayerEntityFeature.PLAY
        | MediaPlayerEntityFeature.VOLUME_SET
    )

    def __init__(self, device, key):
        super().__init__(device, key)
        self._attr_translation_key = None

    @property
    def state(self):
        return STATES.get(self.st.get("media_state"), MediaPlayerState.IDLE)

    @property
    def volume_level(self):
        volume = self.st.get("volume")
        return None if volume is None else volume / 100

    @property
    def media_content_id(self):
        return self.st.get("media_url")

    async def async_play_media(self, media_type: MediaType | str, media_id: str, **kwargs) -> None:
        if media_source.is_media_source_id(media_id):
            play_item = await media_source.async_resolve_media(self.hass, media_id, self.entity_id)
            media_id = play_item.url
        # Relative, signed path: the tablet prefixes its own Home Assistant address.
        url = async_process_play_media_url(self.hass, media_id, allow_relative_url=True)
        await self.device.async_send_command("play_media", url=url)

    async def async_media_stop(self) -> None:
        await self.device.async_send_command("media_stop")

    async def async_media_pause(self) -> None:
        await self.device.async_send_command("media_pause")

    async def async_media_play(self) -> None:
        await self.device.async_send_command("media_play")

    async def async_set_volume_level(self, volume: float) -> None:
        await self.device.async_send_command("volume", value=round(volume * 100))

    async def async_browse_media(self, media_content_type=None, media_content_id=None) -> BrowseMedia:
        return await media_source.async_browse_media(
            self.hass, media_content_id, content_filter=lambda item: item.media_content_type.startswith("audio/")
        )
