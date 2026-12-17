# HA Kiosk

Een eigen kiosk-app voor Home Assistant op Android-tablets, ter vervanging van Fully Kiosk Browser.
Je downloadt de app **vanuit Home Assistant zelf** (ook in de Companion app) en bedient de tablet als toestel in HA.

![Kiosk-app panel](docs/panel.png)

## Onderdelen

| Map | Wat |
|---|---|
| `custom_components/ha_kiosk/` | HA-integratie: zijbalkpagina **Kiosk-app** (download, QR, koppelcode), entities en services. De APK zit in `apk/`. |
| `android/` | De Android-app (Kotlin, Android 8+). |
| `scripts/build_apk.sh` | Bouwt de APK en zet hem in de integratie. |

## Installeren in Home Assistant

1. Kopieer `custom_components/ha_kiosk` naar `/config/custom_components/` (of in HACS → *Custom repositories* → `https://github.com/Watz-webshops/ha-kiosk`, type *Integration*).
2. Herstart HA → **Instellingen → Apparaten & diensten → Integratie toevoegen → HA Kiosk**.
3. In de zijbalk verschijnt **Kiosk-app** (alleen voor beheerders).

## Een tablet instellen

**Snelst, vanuit HA (toestellen met de Companion-app):** open **Kiosk-app** → *Installeren op toestellen met de Companion-app* en klik bij het toestel op **Installeren op dit toestel**. Het toestel krijgt een melding: tik **Installeren** (open de download, tik Installeren) en daarna **Koppelen**. De app koppelt dan vanzelf, met de naam van het toestel. Android vraagt altijd één bevestiging op het toestel zelf; alleen een MDM-systeem kan dat overslaan.

**Handmatig:**

1. Open op de tablet de Companion app (of de browser) → **Kiosk-app** → **Download de app (APK)**, of scan de QR-code.
2. Open de download en sta **apps van deze bron** toe (eenmalige vraag van Android). Installeer.
3. Tik in HA op **Koppelcode maken**. Op de tablet zelf: tik **Open in Kiosk-app**. Anders: vul in de app het adres en de 6-cijferige code in (10 min geldig).
4. De app toont het dashboard en de tablet verschijnt in HA als toestel.

5. Doorloop de **controlelijst** die de app toont (weergeven boven andere apps, batterij niet beperkt, eventueel startscherm). Daarmee start de app vanzelf na een herstart. Terug op te roepen via instellingen → *Automatisch opstarten controleren*.

Instellingen beheer je in HA: per tablet via de entities, of in het paneel **Kiosk-app** → *Instellingen* bij het toestel.
Op de tablet zelf: **tik 5× snel in eender welke hoek** (binnen 4 s) → pincode (standaard `1234`). Of druk in HA op de knop *Instellingen openen*.

**Updates vanuit HA:** sta op de tablet *Onbekende apps installeren* toe voor HA Kiosk (staat in de controlelijst). Zonder device owner vraagt Android bij elke update één bevestiging op de tablet; de update-entity toont "Bevestig de installatie op de tablet" of waarom het mislukte.

**Geen pincode-scherm:** zet op de tablet *Schermvergrendeling* op **Geen** of **Vegen**, en zet bij Samsung *Pincode vragen voor losmaken* (Vastzetten van apps) uit. Anders vraagt Android soms toch je code. De sensor `binary_sensor.<tablet>_device_secure` waarschuwt hiervoor. Met een pincode op het toestel vraagt Android die telkens het scherm echt uitgaat (aan/uit-knop, of als de kiosk niet vooraan staat); geen app kan dat overslaan. De kiosk zelf zet het scherm dan nooit echt uit, alleen zwart.

## Wat je in Home Assistant krijgt (per tablet)

| Entity | Functie |
|---|---|
| `switch.<tablet>_screen` | Scherm aan/uit |
| `number.<tablet>_brightness` | Helderheid 0–100 % |
| `binary_sensor.<tablet>_motion` | Beweging via frontcamera (blijft 30 s aan) |
| `binary_sensor.<tablet>_charging`, `sensor.<tablet>_battery` | Laden, batterij |
| `sensor.<tablet>_light` | Lichtsensor (lux) |
| `button.<tablet>_reload` | Dashboard herladen |
| `update.<tablet>_app` | Toont nieuwe app-versie; **Installeren** werkt de tablet bij |
| `switch.<tablet>_screensaver` | Screensaver (klok) aan/uit |
| `camera.<tablet>_camera`, `image.<tablet>_screenshot` | Foto van de frontcamera, schermafdruk |
| `media_player.<tablet>` | Geluid/TTS afspelen, volume |
| `notify.<tablet>_overlay_message`, `notify.<tablet>_tts` | Melding op het scherm, uitspreken |
| knoppen | Herladen, startpagina, app herstarten, cache wissen, naar voor/achter, beweging simuleren, instellingen openen, herstarten (alleen device owner) |
| diagnose | Batterijtemperatuur, huidige pagina, oriëntatie, geheugen, opslag, wifi, device admin, kiosk-modus, aangesloten, autostart OK, wekreden |

**Instellingen van de app (onder *Configuratie* bij het toestel):**

| Entity | Functie |
|---|---|
| `text.<tablet>_dashboard` | Welk dashboard de tablet toont (pad zoals `/lovelace/hal` of volledige URL) |
| `number.<tablet>_screen_off_after` | Scherm uit na X seconden zonder aanraking/beweging (0 = nooit) |
| `switch.<tablet>_motion_detection` | Scherm aan bij beweging via de camera |
| `number.<tablet>_motion_sensitivity` | Gevoeligheid 1–10 |
| `switch.<tablet>_kiosk_lock` | App vergrendelen (niet te verlaten) |
| `number.<tablet>_screensaver_timer`, `..._screensaver_brightness` | Screensaver na X seconden, helderheid |
| `select.<tablet>_orientation` | Schermoriëntatie vastzetten |
| `switch.<tablet>_maintenance` | Onderhoudsmodus (geen vergrendeling, geen timers) |
| `number.<tablet>_charge_start_at` / `_charge_stop_at`, `text.<tablet>_charger_plug` | Laden begrenzen via een slimme stekker |
| `text.<tablet>_settings_pin` | Nieuwe pincode (4–8 cijfers) voor het menu op de tablet; wordt nooit teruggetoond |

Wijzigingen gelden meteen en blijven op de tablet bewaard. Enkel het adres van Home Assistant stel je op de tablet zelf in.

Services: `ha_kiosk.speak` (tekst uitspreken), `ha_kiosk.load_url` (andere pagina tonen), `ha_kiosk.set_screen`.

Voorbeeld:
```yaml
action: ha_kiosk.load_url
data:
  device_id: <toestel>
  url: /lovelace/camera
```

## Zoom en adres voor tablets

- **Zoom dashboard** (`number.<tablet>_zoom`, 50–150 %, ook in het paneel): kleiner dan 100 % zoomt uit. De tablet toont dan het dashboard zoals op een breder scherm, met dezelfde tegelindeling, maar kleiner. Boven 100 % zoomt ze in.
- **Dashboardbreedte** (`number.<tablet>_layout_width`, px): een vaste breedte, die voorgaat op de zoom. In het paneel vult **Breedte van deze pc gebruiken** de breedte van je pc in, zodat de tablet dezelfde tegelindeling toont als op je pc.
- **`homeassistant.local` op de tablet** (fout `ERR_NAME_NOT_RESOLVED`): Android vindt `.local`-namen vaak niet. Vanaf 1.3.1 zoekt de app Home Assistant dan zelf in het netwerk (zeroconf, `_home-assistant._tcp`) en schakelt ze over op het IP-adres. Ook als het IP-adres van HA later verandert, vindt ze het terug.
- **Adres voor tablets** (bovenaan het paneel): gebruikt in de QR-codes, de koppeling en de Companion-melding. Open je HA via `homeassistant.local`, dan staat daar automatisch het netwerkadres van HA, want Android vindt `.local`-adressen vaak niet. Klik op een QR-code om ze te vergroten.

## Automatisch aanmelden

Vanaf app 1.6.0 meldt HA het dashboard op de tablet zelf aan, zoals de Companion-app dat doet. Er verschijnt nooit een aanmeldscherm, ook niet na een update of herstart.
- De tablets zijn aangemeld als de gebruiker **HA Kiosk**, die de integratie zelf aanmaakt: een gewone gebruiker, geen beheerder. Zie je een dashboard niet, geef die gebruiker dan meer rechten of toegang in *Instellingen → Personen → Gebruikers*.
- Per tablet uit te zetten met `switch.<tablet>_auto_login` (of in het paneel). Dan meld je je weer zelf aan in de webweergave.
- Verwijder je een tablet in het paneel, dan vervalt ook haar toegang.

## Heropenen na sluiten

`number.<tablet>_reopen_after` (seconden, ook in het paneel): staat HA Kiosk zo lang niet vooraan, omdat iemand ze sloot of een andere app opende, dan opent ze zichzelf opnieuw. 0 = uit. Werkt los van de kioskvergrendeling.
- Niet in onderhoudsmodus, niet terwijl het scherm uit is, niet tijdens een app-update, en niet terwijl je in de app-instellingen of de controlelijst zit (ook niet kort nadat die een Android-instelling openden).
- Zonder device owner moet *Weergeven boven andere apps* aanstaan (zie de controlelijst). Anders verschijnt alleen een melding "Tik om de kiosk te openen".
- `sensor.<tablet>_last_reopened` toont wanneer de app zichzelf het laatst heropende, handig voor automatiseringen.

## Laadbegrenzing

Een tablet die altijd aan de lader hangt, spaar je met een **slimme stekker**. Dat werkt op elk toestel: HA zet de stekker uit bij `number.<tablet>_charge_stop_at` en weer aan bij `..._charge_start_at`. Kies de stekker in het paneel of in `text.<tablet>_charger`.

Heeft het toestel zelf een laadbegrenzing (bv. Samsung *Batterij beschermen*, Lenovo *Laadbeveiliging*), zet die dan gewoon aan in de Android-instellingen. De app regelt die niet, want daarvoor zou de tablet eenmalig aan een computer moeten.

## Vergrendeling (zoals Fully's kiosk-modus)

- **Zonder vastpinnen** (vanaf 1.6.3): zet bij de tablet *Scherm vastpinnen* uit (`switch.<tablet>_pin_screen`). Dan vraagt Android nooit "App is vastgezet". De app blijft schermvullend, de terugknop verlaat ze niet, en verlaat iemand ze toch, dan opent ze zichzelf binnen 2 seconden opnieuw. Nodig: *Weergeven boven andere apps* (controlelijst); stel de app best ook in als startscherm.

- **Zonder extra stappen**: zet in de instellingen *Kiosk vergrendelen* aan → Android vraagt het scherm vast te pinnen. Stel de app ook in als **startscherm** (knop in instellingen) zodat ze na een herstart terugkomt.
- **Volledig dicht (aanbevolen voor wandtablets)**: maak de app *device owner*. Dat kan alleen op een tablet **zonder Google-account** (na fabrieksreset), eenmalig via een computer:
  ```bash
  adb shell dpm set-device-owner io.hakiosk.app/.AdminReceiver
  ```
  Daarna: vergrendelen zonder vraag, start automatisch, scherm echt uit, en updates installeren stil.
  Terugdraaien: instellingen → *Device owner verwijderen*.

## Nieuwe versie uitbrengen

1. Verhoog `VERSION_CODE` en `VERSION_NAME` in `android/gradle.properties`, en `version` in `custom_components/ha_kiosk/manifest.json`.
2. `scripts/build_apk.sh` (vereist Android SDK + `android/keystore.properties`).
3. Commit en push naar `main`. GitHub maakt dan zelf de release `vX.Y.Z` aan (workflow `.github/workflows/release.yml`), met de APK erbij.
4. Elke HA-installatie met HA Kiosk ziet de update vanzelf: HACS controleert regelmatig, en de update verschijnt onder **Instellingen → Updates**. Niet willen wachten? HACS → HA Kiosk → ⋮ → *Update informatie*. Installeren en HA herstarten.
5. **HA is leidend:** na de herstart zet HA de nieuwe app vanzelf op elke tablet die verbonden is en achterloopt. Een tablet die later verbindt, krijgt ze dan. Uit te zetten per tablet met `switch.<tablet>_auto_update`.
   - **Stil, zonder vraag op de tablet:** als device owner, of op Android 12+ vanaf app 1.6.1 (die heeft de toestemming *UPDATE_PACKAGES_WITHOUT_USER_ACTION*). De update náár 1.6.1 vraagt dus nog één bevestiging. Op Android 11 of ouder vraagt Android altijd. `binary_sensor.<tablet>_silent_update` toont per tablet of het stil gaat en waarom niet.
   - In *Instellingen → Updates* staat **HA Kiosk** (de integratie, via HACS) apart van **<tablet> · HA Kiosk app** (de app op die tablet). Die laatste verdwijnt vanzelf zodra de tablet bijgewerkt is.

Tip: wil je de integratie zonder klik bijwerken, maak dan zelf een automatisering in HA. Trigger: `update.ha_kiosk_update` wordt *aan*. Acties: `update.install` en daarna `homeassistant.restart`. HACS doet dit zelf niet.

**Bewaar `android/keystore/release.jks` en `android/keystore.properties` veilig** (ze staan in `.gitignore`).
Een APK met een andere sleutel kan niet over de bestaande app heen geïnstalleerd worden.

## Beveiliging

- De download- en versie-URL zijn publiek (de APK bevat geen geheimen); de downloadmanager van Android kan niet inloggen.
- Koppelen vraagt een code die alleen een beheerder in HA kan maken (6 cijfers, 10 min, eenmalig, na 5 foute pogingen vervallen).
- Elke tablet krijgt een eigen token (in HA enkel als hash bewaard). Toestel verwijderen in HA = token ingetrokken.
