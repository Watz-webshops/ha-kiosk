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
    const active = this.shadowRoot.activeElement;
    if (active && ["INPUT", "SELECT"].includes(active.tagName)) return;
    this._render();
  }

  async _setConfig(deviceId, settings) {
    try {
      await this._hass.callWS({ type: "ha_kiosk/set_config", device_id: deviceId, settings });
      this._toast = "Opgeslagen";
    } catch (e) {
      this._toast = "Fout: " + (e.message || e);
    }
    setTimeout(() => this._load(), 800);
    this._render();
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
      ${this._deviceChargeHtml(d)}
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

  _deviceChargeHtml(d) {
    if (!d.connected) return "";
    const cl = (d.state || {}).charge_limit;
    if (!cl) return `<h3>Laadbegrenzing toestel</h3><p class="sub">Werk de app bij om de laadbegrenzing van het toestel te gebruiken.</p>`;
    const c = d.settings || {};
    const id = this._esc(d.device_id);
    const found = Object.entries(cl.candidates || {});
    const keys = [...new Set(["global:protect_battery", ...found.map(([k]) => k), c.charge_limit_key].filter(Boolean))];
    const opts = [`<option value="" ${!c.charge_limit_key ? "selected" : ""}>Automatisch${!c.charge_limit_key && cl.key ? " (" + this._esc(cl.key) + ")" : ""}</option>`]
      .concat(keys.map((k) => `<option value="${this._esc(k)}" ${c.charge_limit_key === k ? "selected" : ""}>${this._esc(k)}${k in (cl.candidates || {}) ? " = " + this._esc(cl.candidates[k]) : ""}</option>`)).join("");
    let status;
    if (!cl.writable) status = `<p class="warn">Toestemming nodig. Sluit de tablet eenmalig aan op een computer met USB-foutopsporing aan en voer uit:<br><code>adb shell pm grant io.hakiosk.app android.permission.WRITE_SECURE_SETTINGS</code></p>`;
    else if (!cl.key) status = `<p class="warn">Geen laadbegrenzings-instelling gevonden op dit toestel. Zet ze eens met de hand aan in de Android-instellingen en klik dan op <i>Opnieuw zoeken</i>.</p>`;
    else if (cl.error === "write_failed") status = `<p class="warn">Schrijven naar ${this._esc(cl.key)} is mislukt.</p>`;
    else status = "";
    const seen = cl.observed_stop != null
      ? `Gezien: het toestel stopte met laden bij <b>${this._esc(cl.observed_stop)} %</b>${cl.observed_at ? " (" + this._esc(new Date(cl.observed_at * 1000).toLocaleString()) + ")" : ""}.`
      : "Nog niet gezien dat het toestel het laden stopte.";
    const now = `<p class="sub"><b>Nu ingesteld door het toestel:</b> ${this._esc(cl.description || "–")}<br>${seen}</p>`;
    return `
      <h3>Laadbegrenzing toestel</h3>
      <p class="sub">Zet de ingebouwde batterijbescherming van het toestel aan of uit (bv. Samsung <i>Batterij beschermen</i>, stopt rond 80-85 %). De app houdt de instelling vast.</p>
      ${now}
      ${status}
      <label class="field toggle"><span>Laadbegrenzing aan</span>
        <input type="checkbox" data-dev="${id}" data-key="device_charge_limit" ${(cl.active ?? c.device_charge_limit === "on") ? "checked" : ""} ${cl.writable && cl.key ? "" : "disabled"}></label>
      <label class="field"><span>Instelling</span>
        <select data-dev="${id}" data-key="charge_limit_key">${opts}</select>
        <small>Gevonden op het toestel: ${found.length ? found.map(([k, v]) => this._esc(k) + "=" + this._esc(v)).join(", ") : "geen"}</small></label>
      <label class="field"><span>Waarde aan / uit</span>
        <span><input type="text" data-dev="${id}" data-key="charge_limit_on" value="${this._esc(c.charge_limit_on || "")}" placeholder="${this._esc(cl.on_value ?? "1")}" style="width:5em">
        <input type="text" data-dev="${id}" data-key="charge_limit_off" value="${this._esc(c.charge_limit_off || "")}" placeholder="${this._esc(cl.off_value ?? "0")}" style="width:5em"></span></label>
      <button class="secondary small" data-dev="${id}" data-cmd="scan_charge_settings">Opnieuw zoeken</button>`;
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
            ${num("screen_timeout", "Scherm uit na", 0, 86400, "s", "0 = nooit" + left(st.seconds_until_screen_off))}
            <label class="field"><span>Zoom dashboard</span>
              <span><input type="range" min="50" max="150" step="5" data-dev="${id}" data-key="zoom" value="${this._esc(c.zoom ?? 100)}"
                oninput="this.nextElementSibling.textContent = this.value + ' %'"> <b>${this._esc(c.zoom ?? 100)} %</b></span>
              <small>Kleiner dan 100 %: uitzoomen, meer tegels zichtbaar. 100 % = normaal.</small></label>
            ${num("layout_width", "Dashboardbreedte (uitzoomen)", 0, 3840, "px", "Of een vaste breedte (gaat voor op zoom): zelfde tegelindeling als op een scherm van deze breedte. 0 = uit.")}
            <p><button class="secondary small" data-dev="${id}" data-pcwidth="1">Breedte van deze pc gebruiken</button></p>
            <label class="field"><span>Oriëntatie</span>
              <select data-dev="${id}" data-key="orientation">${orient}</select></label>
          </div>
          <div>
            <h3>Beweging &amp; vergrendeling</h3>
            ${sw("motion_enabled", "Bewegingsdetectie (camera)", "Scherm aan bij beweging")}
            ${num("motion_sensitivity", "Gevoeligheid", 1, 10, "(1-10)")}
            ${sw("kiosk_lock", "Kioskvergrendeling", "App kan niet verlaten worden")}
            ${sw("maintenance", "Onderhoudsmodus", "Tijdelijk ontgrendeld, geen timers")}
            <label class="field"><span>Nieuwe pincode</span>
              <input type="password" inputmode="numeric" data-dev="${id}" data-key="pin" placeholder="4-8 cijfers" autocomplete="new-password">
              <small>Voor het menu op de tablet (5× tikken in een hoek)</small></label>
            <p class="sub">Wakker door: ${this._esc(st.wake_reason || "–")} ·
              Automatisch opstarten: ${st.autostart_ok ? "✅ in orde" : "❌ niet in orde"}
              (boven andere apps ${yes(autostart.overlay)}, batterij ${yes(autostart.battery_optimization_ignored)}, startscherm ${yes(autostart.home_app)})</p>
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
      this._timer = setInterval(() => this._render(), 1000);
    } catch (e) {
      this._error = e.message || String(e);
    }
    this._render();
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
            <td>${this._esc(d.name)}<div class="sub">${this._esc(d.model)}</div></td>
            <td><span class="dot ${d.connected ? "on" : ""}"></span>${d.connected ? "Online" : "Offline"}</td>
            <td>${this._esc(d.app_version || "–")}${d.app_version && latest && d.app_version !== latest ? ' <span class="warn">update</span>' : ""}</td>
            <td>${d.battery != null ? this._esc(d.battery) + "%" : "–"}</td>
            <td class="right"><button class="secondary small" data-open="${this._esc(d.device_id)}">${this._open === d.device_id ? "Sluiten" : "Instellingen"}</button></td>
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
        this._setConfig(el.dataset.dev, { [key]: value });
      }));
  }
}

customElements.define("ha-kiosk-panel", HaKioskPanel);
