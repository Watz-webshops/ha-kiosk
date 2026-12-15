"""Constants for HA Kiosk."""

DOMAIN = "ha_kiosk"

PANEL_URL_PATH = "ha-kiosk"
STATIC_URL = "/ha_kiosk_static"

SIGNAL_NEW_DEVICE = f"{DOMAIN}_new_device"

PAIRING_CODE_TTL = 600  # seconds
PAIRING_MAX_ATTEMPTS = 5

STORAGE_KEY = f"{DOMAIN}.devices"
STORAGE_VERSION = 1

PLATFORMS = [
    "binary_sensor",
    "button",
    "camera",
    "image",
    "media_player",
    "notify",
    "number",
    "select",
    "sensor",
    "switch",
    "text",
    "update",
]
