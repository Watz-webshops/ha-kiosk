// Sidebar panel "Kiosk-app": download the APK, pair tablets, see paired tablets.
class HaKioskPanel extends HTMLElement {
  constructor() {
    super();
    this.attachShadow({ mode: "open" });
    this._info = null;
    this._pair = null;
    this._error = null;
    this._timer = null;
  }

  set hass(hass) {
    const first = !this._hass;
    this._hass = hass;
    if (first) this._load();
  }

  set narrow(v) { this._narrow = v; }
  set panel(v) { this._panel = v; }

  connectedCallback() {
    this._refresh = setInterval(() => this._hass && this._load(), 15000);
  }

  disconnectedCallback() {
    clearInterval(this._refresh);
    clearInterval(this._timer);
  }

  get _origin() { return window.location.origin; }

  _downloadUrl() {
    const apk = this._info && this._info.apk;
    return apk ? `${this._origin}/api/ha_kiosk/download/${apk.filename}` : null;
  }

  async _load() {
    try {
      // Ask once without QR to learn the filename, then with QR for the download URL.
      const base = await this._hass.callWS({ type: "ha_kiosk/info" });
      this._info = base;
      if (base.apk) {
        this._info = await this._hass.callWS({
          type: "ha_kiosk/info",
          download_url: `${this._origin}/api/ha_kiosk/download/${base.apk.filename}`,
        });
      }
      this._error = null;
    } catch (e) {
      this._error = e.message || String(e);
    }
    this._render();
  }

  async _newCode() {
    try {
      this._pair = await this._hass.callWS({ type: "ha_kiosk/pairing_code", ha_url: this._origin });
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
          <p class="mono">${this._esc(this._origin)}</p>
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
          </tr>`).join("")
      : `<tr><td colspan="4" class="sub">Nog geen tablets gekoppeld.</td></tr>`;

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
        .qr svg { width: 180px; height: 180px; background:#fff; border-radius:8px; }
        .code { font-size: 44px; letter-spacing: 8px; font-weight: 600; font-family: monospace; margin: 4px 0; }
        .mono { font-family: monospace; word-break: break-all; }
        .sub { color: var(--secondary-text-color); font-size: 13px; }
        ol { padding-left: 20px; margin: 8px 0; } li { margin: 4px 0; }
        table { width:100%; border-collapse: collapse; } td { padding: 8px 4px; border-top: 1px solid var(--divider-color, #ddd); vertical-align: top; }
        .dot { display:inline-block; width:8px; height:8px; border-radius:50%; background:#999; margin-right:6px; }
        .dot.on { background: var(--success-color, #43a047); }
        .warn { color: var(--warning-color, #f57c00); font-size: 12px; }
        .err { color: var(--error-color, #db4437); }
      </style>
      <h1>Kiosk-app</h1>
      ${this._error ? `<p class="err">${this._esc(this._error)}</p>` : ""}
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
            <li>Open daarna <b>HA Kiosk</b>.</li>
          </ol>
          <p class="sub">Volledig vergrendelen (device owner)? Zie de README: eenmalig één adb-commando.</p>
        </div>
        <div class="card">
          <h2><span class="step">3</span>Koppelen</h2>
          ${pairHtml}
        </div>
        <div class="card" style="grid-column: 1 / -1">
          <h2>Gekoppelde tablets</h2>
          <table><tbody>${rows}</tbody></table>
          <p class="sub">Elke tablet verschijnt als toestel onder Instellingen → Apparaten → HA Kiosk, met scherm, helderheid, beweging, batterij en alle instellingen van de app.</p>
        </div>
      </div>`;

    const btn = this.shadowRoot.getElementById("pair");
    if (btn) btn.addEventListener("click", () => this._newCode());
  }
}

customElements.define("ha-kiosk-panel", HaKioskPanel);
