# Geplande verbeteringen

## Bewaking: kiosk-app automatisch terug naar voren
**Status:** gebouwd in 1.5.0 als *Heropenen na sluiten* (`number.<tablet>_reopen_after`)

Staat de kioskvergrendeling aan en staat HA Kiosk niet vooraan, dan haalt de app zichzelf na een instelbare tijd terug naar voren. Fully Kiosk heeft deze functie ook.

**Aanleiding:** zonder device owner kan iemand het vastgezette scherm losmaken (Terug + Recent ingedrukt houden). De app blijft dan op de achtergrond. Ze komt alleen terug via de thuisknop (als ze startscherm is), via *Naar de voorgrond halen* in HA, of na een herstart of update.

**Uitwerking:**
- Nieuwe instelling *Terug naar voren na* (seconden, 0 = uit).
  - In HA als `number.<tablet>_foreground_watchdog`.
  - In het paneel bij de instellingen van het toestel.
- In `KioskService` een lus die elke seconde controleert of `MainActivity` vooraan staat. Staat ze er langer dan de ingestelde tijd niet, dan `Launcher.bringToFront()`.
- Niet actief:
  - in onderhoudsmodus;
  - zolang het instellingenmenu of de controlelijst van de app open is;
  - tijdens de bevestiging van een app-update.
- Zonder device owner werkt dit alleen met "Weergeven boven andere apps". Anders verschijnt alleen de melding "Tik om de kiosk te openen".
- Een sensor of attribuut dat meldt wanneer de app zichzelf terughaalde, voor automatiseringen.
