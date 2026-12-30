// Sidebar panel "Kiosk-app": download the APK, pair tablets, see paired tablets.
class HaKioskPanel extends HTMLElement {
  constructor() {
    super();
    this.attachShadow({ mode: "open" });
    this._info = null;
    this._pair = null;
    this._error = null;
    this._timer = null;
    this._open = null; // device_id whose settings are expanded
    this._busy = {};
  }

  set hass(hass) {
    const first = !this._hass;
    this._hass = hass;
    if (first) this._load();
  }

  set narrow(v) { this._narrow = v; }
  set panel(v) { this._panel = v; }

  connectedCallback() {
    this._escKey = (e) => { if (e.key === "Escape" && this._bigQr) { this._bigQr = null; this._render(); } };
    window.addEventListener("keydown", this._escKey);
    this._refresh = setInterval(() => this._hass && this._load(), 10000);
  }

  disconnectedCallback() {
    window.removeEventListener("keydown", this._escKey);
    clearInterval(this._refresh);
    clearInterval(this._timer);
  }

  get _origin() { return window.location.origin; }

  /** True when tablets probably cannot reach this host (mDNS .local or this computer). */
  _unreachable(url) {
    try {
      const h = new URL(url).hostname;
      return h.endsWith(".local") || h === "localhost" || h.startsWith("127.") || h === "::1";
    } catch (e) { return true; }
  }

  /** Address that tablets use: chosen by the user, else this browser's address unless tablets
   *  cannot reach it (.local, localhost), then HA's internal URL / local IP. */
  get _deviceUrl() {
    const saved = localStorage.getItem("ha_kiosk_device_url");
    if (saved) return saved;
    const server = this._info && this._info.device_url;
    return (this._unreachable(this._origin) && server ? server : this._origin).replace(/\/$/, "");
  }

  _downloadUrl() {
    const apk = this._info && this._info.apk;
    return apk ? `${this._deviceUrl}/api/ha_kiosk/download/${apk.filename}` : null;
  }

  async _load() {
    try {
      // Ask once without QR to learn the filename, then with QR for the download URL.
      const base = await this._hass.callWS({ type: "ha_kiosk/info" });
      this._info = base;
      if (base.apk) {
        this._info = await this._hass.callWS({
          type: "ha_kiosk/info",
          download_url: `${this._deviceUrl}/api/ha_kiosk/download/${base.apk.filename}`,
        });
      }
      this._error = null;
    } catch (e) {
      this._error = e.message || String(e);
    }
    try {
      this._companions = (await this._hass.callWS({ type: "ha_kiosk/companion_devices" })).devices;
    } catch (e) {
      this._companions = [];
    }
    this._applyPending();
    if (this._editing()) return;
    this._render();
  }

  async _setConfig(deviceId, settings) {
    // Show the new value right away (the tablet confirms it a moment later); otherwise the
    // control jumps back to the old value and it looks as if nothing was saved.
    this._pending = this._pending || {};
    this._pending[deviceId] = { ...((this._pending[deviceId] || {}).settings || {}), ...settings };
    this._pending[deviceId] = { settings: this._pending[deviceId], until: Date.now() + 15000 };
    this._applyPending();
    try {
      await this._hass.callWS({ type: "ha_kiosk/set_config", device_id: deviceId, settings });
      this._toast = "Opgeslagen";
    } catch (e) {
      this._toast = "Fout: " + (e.message || e);
    }
    setTimeout(() => this._load(), 800);
    this._render();
  }

  /** Keep values just changed in the panel until the tablet reports them (or 15 s passed), so
   *  a refresh in between does not show the old value. */
  _applyPending() {
    if (!this._pending || !this._info) return;
    for (const d of this._info.devices || []) {
      const p = this._pending[d.device_id];
      if (!p) continue;
      const confirmed = Object.entries(p.settings).every(([k, v]) => (d.settings || {})[k] === v);
      if (confirmed || Date.now() > p.until) { delete this._pending[d.device_id]; continue; }
      d.settings = { ...(d.settings || {}), ...p.settings };
    }
  }

  async _invite(service) {
    try {
      await this._hass.callWS({ type: "ha_kiosk/invite", notify_service: service, ha_url: this._deviceUrl });
      this._toast = "Melding verstuurd: tik op het toestel op Installeren en daarna op Koppelen";
    } catch (e) {
      this._toast = "Fout: " + (e.message || e);
    }
    this._render();
  }

  _companionHtml() {
    const list = this._companions || [];
    const rows = list.length
      ? list.map((c) => `
          <tr>
            <td>${this._esc(c.name)}<div class="sub">${this._esc(c.model)}</div></td>
            <td>${c.paired ? "✅ HA Kiosk gekoppeld" : ""}</td>
            <td><button class="${c.paired ? "secondary " : ""}small" data-invite="${this._esc(c.notify_service)}">${c.paired ? "Opnieuw sturen" : "Installeren op dit toestel"}</button></td>
          </tr>`).join("")
      : `<tr><td class="sub">Geen Android-toestellen met de Home Assistant Companion-app gevonden.</td></tr>`;
    return `
        <div class="card" style="grid-column: 1 / -1">
          <h2>Installeren op toestellen met de Companion-app</h2>
          <p class="sub">Kies een toestel: het krijgt een melding met twee knoppen. <b>Installeren</b> downloadt de app (open de download en tik op Installeren), daarna koppelt <b>Koppelen</b> de app vanzelf met dit Home Assistant. De koppeling blijft 24 uur geldig. Android vraagt altijd één bevestiging op het toestel zelf; zonder MDM kan geen app dat overslaan.</p>
          <p class="sub">Adres dat het toestel gebruikt: <b>${this._esc(this._deviceUrl)}</b> (in te stellen bovenaan deze pagina).</p>
          <table><tbody>${rows}</tbody></table>
        </div>`;
  }

  async _remove(deviceId, name) {
    if (!confirm(`"${name}" verwijderen uit HA Kiosk? De tablet en haar entiteiten verdwijnen uit Home Assistant. Een tablet die nog bestaat, moet daarna opnieuw gekoppeld worden.`)) return;
    try {
      await this._hass.callWS({ type: "ha_kiosk/remove_device", device_id: deviceId });
      this._toast = "Verwijderd";
      if (this._open === deviceId) this._open = null;
    } catch (e) {
      this._toast = "Fout: " + (e.message || e);
    }
    this._load();
  }

  async _command(deviceId, command) {
    try {
      await this._hass.callWS({ type: "ha_kiosk/command", device_id: deviceId, command });
      this._toast = "Verstuurd";
    } catch (e) {
      this._toast = "Fout: " + (e.message || e);
    }
    setTimeout(() => this._load(), 800);
    this._render();
  }

  async _setOptions(deviceId, options) {
    try {
      await this._hass.callWS({ type: "ha_kiosk/set_options", device_id: deviceId, ...options });
      this._toast = "Opgeslagen";
    } catch (e) {
      this._toast = "Fout: " + (e.message || e);
    }
    setTimeout(() => this._load(), 500);
    this._render();
  }

  _chargeHtml(d) {
    const o = d.options || {};
    const id = this._esc(d.device_id);
    const plugs = Object.keys(this._hass.states)
      .filter((e) => /^(switch|light|input_boolean)\./.test(e)).sort()
      .map((e) => `<option value="${this._esc(e)}">${this._esc(this._hass.states[e].attributes.friendly_name || e)}</option>`).join("");
    const plug = o.charger_entity && this._hass.states[o.charger_entity];
    return `
      <h3>Laden via slimme stekker</h3>
      <p class="sub">Werkt op elk toestel: HA zet de stekker uit bij het maximum en weer aan bij het minimum.</p>
      <label class="field"><span>Laadstekker</span>
        <input type="text" list="plugs-${id}" data-dev="${id}" data-opt="charger_entity" value="${this._esc(o.charger_entity || "")}" placeholder="switch.lader_tablet">
        <small>${plug ? "Nu: " + this._esc(plug.state) : (o.charger_entity ? "Entity niet gevonden" : "Leeg = uit")}</small></label>
      <datalist id="plugs-${id}">${plugs}</datalist>
      <label class="field"><span>Laden starten bij</span>
        <span><input type="number" data-dev="${id}" data-opt="charge_min" min="5" max="95" step="5" value="${this._esc(o.charge_min ?? 20)}"> %</span></label>
      <label class="field"><span>Laden stoppen bij</span>
        <span><input type="number" data-dev="${id}" data-opt="charge_max" min="10" max="100" step="5" value="${this._esc(o.charge_max ?? 80)}"> %</span></label>`;
  }

  _settingsHtml(d) {
    const c = d.settings || {};
    const st = d.state || {};
    const id = this._esc(d.device_id);
    const num = (key, label, min, max, unit, hint = "") => `
      <label class="field"><span>${label}</span>
        <span><input type="number" data-dev="${id}" data-key="${key}" min="${min}" max="${max}" value="${this._esc(c[key] ?? st[key] ?? "")}"> ${unit}</span>
        ${hint ? `<small>${hint}</small>` : ""}</label>`;
    const sw = (key, label, hint = "", dflt = false) => `
      <label class="field toggle"><span>${label}</span>
        <input type="checkbox" data-dev="${id}" data-key="${key}" ${(c[key] ?? dflt) ? "checked" : ""}>
        ${hint ? `<small>${hint}</small>` : ""}</label>`;
    const orient = [["auto", "Automatisch"], ["portrait", "Staand"], ["landscape", "Liggend"],
      ["reverse_portrait", "Staand (omgekeerd)"], ["reverse_landscape", "Liggend (omgekeerd)"]]
      .map(([v, l]) => `<option value="${v}" ${c.orientation === v ? "selected" : ""}>${l}</option>`).join("");
    const left = (s) => (s == null ? "" : ` (nog ${s} s)`);
    const autostart = st.autostart || {};
    const yes = (b) => (b ? "✅" : "❌");
    if (!d.connected) return `<div class="settings"><p class="sub">Tablet is offline: de app-instellingen kunnen pas gewijzigd worden als ze verbonden is.</p><div class="cols"><div>${this._chargeHtml(d)}</div></div></div>`;
    if (!d.settings || !Object.keys(d.settings).length)
      return `<div class="settings"><p class="sub">Deze app-versie (${this._esc(d.app_version)}) meldt nog geen instellingen. Werk de app bij.</p></div>`;
    return `
      <div class="settings">
        <div class="cols">
          <div>
            <h3>Scherm</h3>
            <label class="field"><span>Dashboard</span>
              <input type="text" data-dev="${id}" data-key="dashboard_path" value="${this._esc(c.dashboard_path)}" placeholder="/lovelace/0">
              <small>Pad (bv. /lovelace/keuken) of volledige URL</small></label>
            ${num("brightness", "Helderheid", 0, 100, "%")}
            ${num("screensaver_timeout", "Screensaver (klok) na", 0, 86400, "s", "0 = nooit" + left(st.seconds_until_screensaver))}
            ${num("screensaver_brightness", "Helderheid screensaver", 0, 100, "%")}
            ${sw("always_on", "Altijd aan (AOD)", "Het scherm gaat nooit vanzelf uit (Scherm uit na wordt genegeerd) en dimt na de ingestelde tijd; aanraking of beweging maakt het weer fel. Een automatisering of de knop Scherm uit kan het scherm wel uitzetten. ⚠️ Niet voor tablets of telefoons met een OLED/AMOLED-scherm (bv. Samsung Galaxy): een dashboard dat altijd in beeld is, kan inbranden, ook gedimd. LCD-schermen hebben hier geen last van. Nodig: app 1.7.1")}
            ${c.always_on ? `<div class="aod">
              ${num("dim_after", "↳ Dimmen na", 0, 86400, "s", "Het dashboard blijft in beeld, alleen minder fel. 0 = niet dimmen. Aanraking, en beweging als Bewegingsdetectie aanstaat, maakt het weer fel." + (st.dimmed === true ? " <b>Nu gedimd.</b>" : st.dimmed === false ? " Nu niet gedimd." : ""))}
              ${num("dim_brightness", "↳ Helderheid gedimd", 0, 100, "%", "Ten opzichte van de normale helderheid (ook bij automatische helderheid): 50 % = half zo fel, 20 % = duidelijk gedimd. Nodig: app 1.7.5")}
            </div>` : ""}
            ${num("screen_timeout", "Scherm uit na", 0, 86400, "s", c.always_on ? "<b>Genegeerd: Altijd aan staat aan.</b>" : "0 = nooit" + left(st.seconds_until_screen_off))}
            <label class="field"><span>Zoom dashboard</span>
              <span><input type="range" min="50" max="150" step="5" data-dev="${id}" data-key="zoom" value="${this._esc(c.zoom ?? 100)}"
                oninput="this.nextElementSibling.textContent = this.value + ' %'"> <b>${this._esc(c.zoom ?? 100)} %</b></span>
              <small>Kleiner dan 100 %: uitzoomen, meer tegels zichtbaar. 100 % = normaal.</small></label>
            ${num("layout_width", "Dashboardbreedte (uitzoomen)", 0, 3840, "px", "Of een vaste breedte (gaat voor op zoom): zelfde tegelindeling als op een scherm van deze breedte. 0 = uit. Een zoom kiezen zet dit weer op 0.")}
            <p><button class="secondary small" data-dev="${id}" data-pcwidth="1">Breedte van deze pc gebruiken</button></p>
            <label class="field"><span>Oriëntatie</span>
              <select data-dev="${id}" data-key="orientation">${orient}</select></label>
          </div>
          <div>
            <h3>Beweging &amp; vergrendeling</h3>
            ${sw("motion_enabled", "Bewegingsdetectie (camera)", "Scherm aan bij beweging")}
            ${num("motion_sensitivity", "Gevoeligheid", 1, 10, "(1-10)")}
            ${sw("kiosk_lock", "Kioskvergrendeling", "App kan niet verlaten worden: ze opent zichzelf binnen 2 s opnieuw (zonder de melding 'App is vastgezet')")}
            ${num("reopen_after", "Heropenen na sluiten", 0, 3600, "s", "Staat de app zoveel seconden niet vooraan (gesloten, andere app geopend), dan opent ze zichzelf opnieuw. Niet in onderhoudsmodus. " +
              (c.kiosk_lock
                ? "<b>Kioskvergrendeling staat aan: de app komt dan altijd terug, bij 0 na 2 s.</b> Wil je de app kunnen verlaten, zet dan Kioskvergrendeling uit (of tijdelijk Onderhoudsmodus aan)."
                : "0 = uit."))}
            ${sw("maintenance", "Onderhoudsmodus", "Tijdelijk ontgrendeld, geen timers")}
            <label class="field"><span>Nieuwe pincode</span>
              <input type="password" inputmode="numeric" data-dev="${id}" data-key="pin" placeholder="4-8 cijfers" autocomplete="new-password">
              <small>Voor het menu op de tablet (5× tikken in een hoek).
                ${st.pin_custom === true ? "✅ Eigen pincode ingesteld." : st.pin_custom === false ? "⚠️ Nog de standaardpincode 1234: stel een eigen pincode in." : "Of er een pincode is ingesteld, toont de tablet vanaf app 1.6.2."}</small></label>
            <p class="sub">Wakker door: ${this._esc(st.wake_reason || "–")} ·
              Automatisch opstarten: ${st.autostart_ok ? "✅ in orde" : "❌ niet in orde"}
              (boven andere apps ${yes(autostart.overlay)}, batterij ${yes(autostart.battery_optimization_ignored)}, startscherm ${yes(autostart.home_app)})</p>
            ${sw("auto_login", "Automatisch aanmelden", "Het dashboard wordt door HA aangemeld als gebruiker 'HA Kiosk': nooit een aanmeldscherm, ook niet na een update. Nodig: app 1.6.0", true)}
            ${sw("auto_update", "Automatisch bijwerken", "HA leidend: een nieuwere app in HA wordt vanzelf op deze tablet gezet", true)}
            <p class="sub">Stil bijwerken: ${st.silent_update ? "✅ ja, zonder vraag op de tablet" : "❌ nee, de tablet vraagt één bevestiging" + (st.silent_update_reason ? " (" + this._esc(st.silent_update_reason) + ")" : "")}</p>
            ${st.update_status ? `<p class="sub">App-update: ${this._esc(st.update_status)}</p>` : ""}
            ${st.install_allowed === false ? `<p class="warn">Updates vanuit HA: sta op de tablet <i>Onbekende apps installeren</i> toe voor HA Kiosk (controlelijst in de app).</p>` : ""}
            ${autostart.device_secure ? `<p class="warn">Dit toestel heeft een pincode/vingerafdruk-vergrendeling. Android vraagt die telkens het scherm echt uitgaat (aan/uit-knop, of als de kiosk niet vooraan staat), en geen app kan dat overslaan. Zet ze uit (Schermvergrendeling: Geen of Vegen) voor een kiosk.</p>` : ""}
          </div>
          <div>${this._chargeHtml(d)}</div>
        </div>
        <div class="actions">
          ${[["screen_on", "Scherm aan"], ["screen_off", "Scherm uit"], ["screensaver_on", "Screensaver"],
             ["reload", "Herladen"], ["load_start_url", "Startpagina"], ["restart_app", "Browser herstarten"],
             ["clear_cache", "Cache wissen"], ["to_foreground", "Naar voorgrond"], ["open_settings", "Instellingen op tablet"],
             ["install_update", "App bijwerken"]]
            .map(([cmd, l]) => `<button class="secondary small" data-dev="${id}" data-cmd="${cmd}">${l}</button>`).join("")}
        </div>
      </div>`;
  }

  async _newCode() {
    try {
      this._pair = await this._hass.callWS({ type: "ha_kiosk/pairing_code", ha_url: this._deviceUrl });
      clearInterval(this._timer);
      // Countdown of the code; never while typing in a field (a re-render would wipe the input).
      this._timer = setInterval(() => {
        if (!this._pair || this._pair.expires * 1000 < Date.now()) clearInterval(this._timer);
        if (!this._editing()) this._render();
      }, 1000);
    } catch (e) {
      this._error = e.message || String(e);
    }
    this._render();
  }

  /** A field has focus: re-rendering now would lose what is being typed. */
  _editing() {
    const a = this.shadowRoot.activeElement;
    return !!a && ["INPUT", "SELECT", "TEXTAREA"].includes(a.tagName) && a.type !== "range" && a.type !== "checkbox";
  }

  _esc(s) {
    return String(s ?? "").replace(/[&<>"']/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[c]));
  }

  _render() {
    const info = this._info;
    const apk = info && info.apk;
    const url = this._downloadUrl();
    let pairHtml = `<button id="pair">Koppelcode maken</button>`;
    if (this._pair) {
      const left = Math.max(0, Math.round(this._pair.expires - Date.now() / 1000));
      if (left > 0) {
        const m = Math.floor(left / 60), s = String(left % 60).padStart(2, "0");
        pairHtml = `
          <div class="code">${this._esc(this._pair.code)}</div>
          <p>Geldig nog ${m}:${s}. Vul in de app deze code en dit adres in:</p>
          <p class="mono">${this._esc(this._deviceUrl)}</p>
          <p>Op de tablet zelf? <a class="btn" href="${this._esc(this._pair.link)}">Open in Kiosk-app</a></p>
          <p>Andere tablet? Scan deze code met de camera:</p>
          <div class="qr">${this._pair.qr_svg || ""}</div>
          <button id="pair" class="secondary">Nieuwe code</button>`;
      } else {
        clearInterval(this._timer);
        pairHtml = `<p>Code verlopen.</p><button id="pair">Nieuwe koppelcode</button>`;
      }
    }

    const devices = (info && info.devices) || [];
    const latest = apk && apk.version_name;
    const rows = devices.length
      ? devices.map((d) => `
          <tr>
            <td>${this._esc(d.name)}<div class="sub">${this._esc(d.model)}</div>${d.duplicate_of ? `<div class="warn">Waarschijnlijk een oude koppeling van "${this._esc(d.duplicate_of)}"</div>` : ""}</td>
            <td><span class="dot ${d.connected ? "on" : ""}"></span>${d.connected ? "Online" : "Offline"}</td>
            <td>${this._esc(d.app_version || "–")}${d.app_version && latest && d.app_version !== latest ? ' <span class="warn">update</span>' : ""}</td>
            <td>${d.battery != null ? this._esc(d.battery) + "%" : "–"}</td>
            <td class="right">${d.connected ? "" : `<button class="secondary small" data-remove="${this._esc(d.device_id)}" data-name="${this._esc(d.name)}">Verwijderen</button> `}<button class="secondary small" data-open="${this._esc(d.device_id)}">${this._open === d.device_id ? "Sluiten" : "Instellingen"}</button></td>
          </tr>
          ${this._open === d.device_id ? `<tr class="open"><td colspan="5">${this._settingsHtml(d)}</td></tr>` : ""}`).join("")
      : `<tr><td colspan="5" class="sub">Nog geen tablets gekoppeld.</td></tr>`;

    this.shadowRoot.innerHTML = `
      <style>
        :host { display:block; padding:16px; font-family: var(--paper-font-body1_-_font-family, Roboto, sans-serif);
                color: var(--primary-text-color); background: var(--primary-background-color); min-height:100vh; box-sizing:border-box; }
        h1 { font-size: 24px; font-weight: 400; margin: 8px 0 16px; }
        .grid { display:grid; gap:16px; grid-template-columns: repeat(auto-fit, minmax(320px, 1fr)); max-width:1100px; }
        .card { background: var(--card-background-color, #fff); border-radius: 12px; padding: 16px 20px;
                box-shadow: var(--ha-card-box-shadow, 0 1px 3px rgba(0,0,0,.15)); }
        h2 { font-size: 18px; font-weight: 500; margin: 0 0 8px; }
        .step { color: var(--primary-color); font-weight: 600; margin-right: 6px; }
        a.btn, button { display:inline-block; background: var(--primary-color); color: var(--text-primary-color, #fff);
                border:0; border-radius: 8px; padding: 10px 18px; font-size: 15px; text-decoration:none; cursor:pointer; }
        button.secondary { background: transparent; color: var(--primary-color); border: 1px solid var(--primary-color); }
        .qr { cursor: zoom-in; max-width: 260px; }
        .qr svg { display:block; width:100%; height:auto; aspect-ratio:1/1; shape-rendering:crispEdges; border-radius:8px; }
        .qrbig { position: fixed; inset: 0; background: rgba(0,0,0,.75); display:flex; align-items:center; justify-content:center; z-index: 10; cursor: zoom-out; }
        .qrbig div { width: 80vmin; height: 80vmin; background:#fff; border-radius: 12px; }
        .qrbig svg { display:block; width:100%; height:100%; shape-rendering:crispEdges; }
        .addr { display:flex; flex-wrap:wrap; gap:8px; align-items:center; margin: 0 0 16px; max-width:1100px; box-sizing:border-box; }
        .addr input { flex: 1 1 260px; background: var(--card-background-color); color: var(--primary-text-color);
                border: 1px solid var(--divider-color, #888); border-radius: 6px; padding: 8px; font-size: 14px; }
        .code { font-size: 44px; letter-spacing: 8px; font-weight: 600; font-family: monospace; margin: 4px 0; }
        .mono { font-family: monospace; word-break: break-all; }
        .sub { color: var(--secondary-text-color); font-size: 13px; }
        ol { padding-left: 20px; margin: 8px 0; } li { margin: 4px 0; }
        table { width:100%; border-collapse: collapse; } td { padding: 8px 4px; border-top: 1px solid var(--divider-color, #ddd); vertical-align: top; }
        .dot { display:inline-block; width:8px; height:8px; border-radius:50%; background:#999; margin-right:6px; }
        .dot.on { background: var(--success-color, #43a047); }
        .warn { color: var(--warning-color, #f57c00); font-size: 12px; }
        .err { color: var(--error-color, #db4437); }
        button.small { padding: 6px 12px; font-size: 13px; margin: 2px; }
        td.right { text-align: right; }
        tr.open td { border-top: 0; background: var(--secondary-background-color, rgba(127,127,127,.08)); border-radius: 8px; }
        .settings { padding: 8px 12px; }
        .settings h3 { font-size: 15px; font-weight: 500; margin: 8px 0; }
        .cols { display: grid; grid-template-columns: repeat(auto-fit, minmax(280px, 1fr)); gap: 8px 32px; }
        .aod { margin-left: 16px; padding-left: 10px; border-left: 2px solid var(--divider-color); }
        .field { display: grid; grid-template-columns: 1fr auto; align-items: center; gap: 2px 12px; margin: 10px 0; }
        .field small { grid-column: 1 / -1; color: var(--secondary-text-color); font-size: 12px; }
        .field input[type=number] { width: 90px; }
        .field input[type=text], .field input[type=password], .field select { width: 210px; }
        .field input, .field select { background: var(--card-background-color); color: var(--primary-text-color);
                border: 1px solid var(--divider-color, #888); border-radius: 6px; padding: 6px 8px; font-size: 14px; }
        .field.toggle input { width: 20px; height: 20px; accent-color: var(--primary-color); }
        .actions { margin-top: 12px; border-top: 1px solid var(--divider-color, #ddd); padding-top: 10px; }
        .toast { position: fixed; bottom: 24px; left: 50%; transform: translateX(-50%); background: #323232; color: #fff;
                 padding: 10px 18px; border-radius: 8px; font-size: 14px; }
      </style>
      <h1>Kiosk-app</h1>
      ${this._error ? `<p class="err">${this._esc(this._error)}</p>` : ""}
      ${info && (!info.running_version || info.running_version !== info.installed_version) ? `<p class="err">HA Kiosk ${this._esc(info.installed_version || "")} is geïnstalleerd, maar Home Assistant draait nog de vorige versie. Herstart Home Assistant volledig: Instellingen → Systeem → ⏻ → <b>Home Assistant herstarten</b> (niet "Snel herladen").</p>` : ""}
      <div class="card addr">
        <label for="addr"><b>Adres voor tablets</b></label>
        <input id="addr" type="text" value="${this._esc(this._deviceUrl)}" placeholder="http://192.168.1.10:8123">
        ${localStorage.getItem("ha_kiosk_device_url") ? `<button class="secondary small" id="addr-reset">Automatisch</button>` : ""}
        ${this._unreachable(this._deviceUrl) ? `<span class="warn" style="flex-basis:100%">Let op: tablets vinden ${this._esc(new URL(this._deviceUrl).host)} vaak niet (ERR_NAME_NOT_RESOLVED). Gebruik het IP-adres${this._info && this._info.device_url && !this._unreachable(this._info.device_url) ? ": <b>" + this._esc(this._info.device_url) + "</b> (klik op Automatisch)" : ""}.</span>` : ""}
        <span class="sub" style="flex-basis:100%">Gebruikt in de QR-codes, de koppeling en de Companion-melding.${
          this._unreachable(this._origin) ? ` Je opent HA nu via <b>${this._esc(new URL(this._origin).host)}</b>; tablets vinden zo'n adres vaak niet, daarom staat hier het adres in je netwerk.` : ""}</span>
      </div>
      ${this._bigQr ? `<div class="qrbig" id="qrbig"><div>${this._bigQr}</div></div>` : ""}
      <div class="grid">
        <div class="card">
          <h2><span class="step">1</span>App downloaden</h2>
          ${apk ? `
            <p>Versie ${this._esc(apk.version_name)}</p>
            <p><a class="btn" href="${this._esc(url)}" download="${this._esc(apk.filename)}">Download de app (APK)</a></p>
            <p class="sub">Of scan met de tablet:</p>
            <div class="qr">${info.qr_svg || ""}</div>
          ` : `<p class="err">Er zit geen APK in de integratie. Bouw de app en kopieer ze naar <span class="mono">custom_components/ha_kiosk/apk/</span>.</p>`}
        </div>
        <div class="card">
          <h2><span class="step">2</span>Installeren</h2>
          <ol>
            <li>Open <b>Mijn bestanden → Downloads</b> en tik op het APK-bestand. (Vanuit de melding van de Home Assistant-app opent het op sommige toestellen, zoals Samsung, niet.)</li>
            <li>Android vraagt om <b>apps van deze bron toe te staan</b>: zet dit aan voor de Home Assistant-app of Bestanden.</li>
            <li>Tik op <b>Installeren</b>. Waarschuwt Play Protect? Kies <b>Meer details → Toch installeren</b>.</li>
            <li>Open daarna <b>HA Kiosk</b> en volg de controlelijst voor automatisch opstarten.</li>
          </ol>
          <p class="sub">Volledig vergrendelen (device owner)? Zie de README: eenmalig één adb-commando.</p>
        </div>
        <div class="card">
          <h2><span class="step">3</span>Koppelen</h2>
          ${pairHtml}
        </div>
        ${this._companionHtml()}
        <div class="card" style="grid-column: 1 / -1">
          <h2>Gekoppelde tablets</h2>
          <table><tbody>${rows}</tbody></table>
          <p class="sub">Elke tablet verschijnt ook als toestel onder Instellingen → Apparaten → HA Kiosk, met alle bediening, sensoren en instellingen voor automatiseringen.</p>
        </div>
      </div>
      ${this._toast ? `<div class="toast">${this._esc(this._toast)}</div>` : ""}`;
    if (this._toast) { clearTimeout(this._toastTimer); this._toastTimer = setTimeout(() => { this._toast = null; this._render(); }, 2000); }

    const addr = this.shadowRoot.getElementById("addr");
    if (addr) addr.addEventListener("change", () => {
      const v = addr.value.trim().replace(/\/$/, "");
      if (v && !/^https?:\/\/\S+$/.test(v)) { this._toast = "Adres moet beginnen met http:// of https://"; this._render(); return; }
      if (v) localStorage.setItem("ha_kiosk_device_url", v); else localStorage.removeItem("ha_kiosk_device_url");
      this._pair = null;
      this._load();
    });
    const reset = this.shadowRoot.getElementById("addr-reset");
    if (reset) reset.addEventListener("click", () => { localStorage.removeItem("ha_kiosk_device_url"); this._pair = null; this._load(); });
    this.shadowRoot.querySelectorAll(".qr").forEach((q) =>
      q.addEventListener("click", () => { this._bigQr = q.innerHTML; this._render(); }));
    const big = this.shadowRoot.getElementById("qrbig");
    if (big) big.addEventListener("click", () => { this._bigQr = null; this._render(); });
    this.shadowRoot.querySelectorAll("[data-pcwidth]").forEach((b) =>
      b.addEventListener("click", () => {
        const w = Math.round(this.getBoundingClientRect().width / 10) * 10;
        this._setConfig(b.dataset.dev, { layout_width: w });
      }));
    const btn = this.shadowRoot.getElementById("pair");
    if (btn) btn.addEventListener("click", () => this._newCode());
    this.shadowRoot.querySelectorAll("[data-open]").forEach((b) =>
      b.addEventListener("click", () => {
        this._open = this._open === b.dataset.open ? null : b.dataset.open;
        this._render();
      }));
    this.shadowRoot.querySelectorAll("[data-remove]").forEach((b) =>
      b.addEventListener("click", () => this._remove(b.dataset.remove, b.dataset.name)));
    this.shadowRoot.querySelectorAll("[data-invite]").forEach((b) =>
      b.addEventListener("click", () => this._invite(b.dataset.invite)));
    this.shadowRoot.querySelectorAll("[data-cmd]").forEach((b) =>
      b.addEventListener("click", () => this._command(b.dataset.dev, b.dataset.cmd)));
    this.shadowRoot.querySelectorAll("[data-opt]").forEach((el) =>
      el.addEventListener("change", () => {
        const key = el.dataset.opt;
        const value = el.type === "number" ? Number(el.value) : el.value.trim();
        this._setOptions(el.dataset.dev, { [key]: value });
      }));
    this.shadowRoot.querySelectorAll("[data-key]").forEach((el) =>
      el.addEventListener("change", () => {
        const key = el.dataset.key;
        let value;
        if (el.type === "checkbox") value = el.checked;
        else if ((el.type === "number" || el.type === "range")) value = Number(el.value);
        else value = el.value.trim();
        if (key === "pin" && !/^[0-9]{4,8}$/.test(value)) { this._toast = "Pincode: 4 tot 8 cijfers"; this._render(); return; }
        // Zoom only works without a fixed dashboard width (that one wins): choosing a zoom
        // switches the fixed width off.
        const extra = key === "zoom" ? { layout_width: 0 } : {};
        this._setConfig(el.dataset.dev, { [key]: value, ...extra });
      }));
  }
}

customElements.define("ha-kiosk-panel", HaKioskPanel);
