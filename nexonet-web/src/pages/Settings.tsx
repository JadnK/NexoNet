import { useEffect, useState } from "react";
import { api, type Overview, type UpdateInfo } from "../api";
import { OPEN_UPDATE_EVENT } from "../components/UpdateDialog";
import { relTime } from "../format";
import { Check, Field, Loading, Notice, PageHeader, useFeedback } from "../ui";

interface SettingsData {
  values: Record<string, string | boolean>;
  node: {
    name: string;
    webPort: number;
    clusterPort: number;
    internalHost: string;
    publicHost: string;
    runAsUser: string;
    dataDir: string;
  };
}

/** Renders the most common MiniMessage colour tags for the MOTD preview. */
function MiniPreview({ text }: { text: string }) {
  const colors: Record<string, string> = {
    black: "#000", dark_blue: "#00a", dark_green: "#0a0", dark_aqua: "#0aa", dark_red: "#a00", dark_purple: "#a0a",
    gold: "#fa0", gray: "#aaa", grey: "#aaa", dark_gray: "#555", blue: "#55f", green: "#5f5", aqua: "#5ff",
    red: "#f55", light_purple: "#f5f", yellow: "#ff5", white: "#fff",
  };
  const parts: { text: string; color: string; bold: boolean }[] = [];
  let color = "#aaa";
  let bold = false;
  for (const token of text.split(/(<[^>]+>)/)) {
    const tag = token.match(/^<(\/?)([a-z_#0-9]+)>$/);
    if (tag) {
      if (tag[1]) {
        color = "#aaa";
        bold = false;
      } else if (tag[2] === "bold" || tag[2] === "b") bold = true;
      else if (colors[tag[2]]) color = colors[tag[2]];
      else if (tag[2].startsWith("#")) color = tag[2];
    } else if (token) parts.push({ text: token, color, bold });
  }
  return (
    <div style={{ background: "#111", padding: "8px 12px", borderRadius: 4, fontFamily: "var(--mono)", fontSize: 13, minHeight: 34 }}>
      {parts.map((p, i) => (
        <span key={i} style={{ color: p.color, fontWeight: p.bold ? 700 : 400 }}>
          {p.text}
        </span>
      ))}
    </div>
  );
}

export default function Settings() {
  const [data, setData] = useState<SettingsData | null>(null);
  const [values, setValues] = useState<Record<string, string>>({});
  const [paused, setPaused] = useState(false);
  const [update, setUpdate] = useState<UpdateInfo | null>(null);
  const { toast, fail, confirm } = useFeedback();

  const load = async () => {
    const result = await api.get<SettingsData>("/api/settings");
    setData(result);
    const strings: Record<string, string> = {};
    Object.entries(result.values).forEach(([k, v]) => (strings[k] = String(v)));
    setValues(strings);
    const overview = await api.get<Overview>("/api/overview");
    setPaused(overview.autoScalerPaused);
    api.get<UpdateInfo>("/api/system/update").then(setUpdate).catch(() => undefined);
  };

  useEffect(() => {
    load().catch(fail);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  if (!data) return <Loading />;

  const v = (key: string) => values[key] ?? "";
  const set = (key: string, value: string) => setValues({ ...values, [key]: value });
  const bool = (key: string) => v(key) === "true";

  const save = async () => {
    const body = { ...values };
    delete body["minecraft.eulaAccepted"];
    try {
      await api.put("/api/settings", body);
      toast("Einstellungen gespeichert – Proxies übernehmen sie sofort");
    } catch (e) {
      fail(e);
    }
  };

  const eula = async (accepted: boolean) => {
    try {
      await api.post("/api/settings/eula", { accepted });
      set("minecraft.eulaAccepted", String(accepted));
      toast(accepted ? "EULA akzeptiert" : "EULA-Zustimmung zurückgezogen");
    } catch (e) {
      fail(e);
    }
  };

  return (
    <>
      <PageHeader
        title="Einstellungen"
        sub="Gelten für das ganze Netzwerk."
        actions={
          <button className="btn primary" onClick={save}>
            Speichern
          </button>
        }
      />
      <div className="form-block">
        <div className="explain">
          <h2>Netzwerk</h2>
          <p>Name, Proxy-Art und Spielerlimit.</p>
        </div>
        <div className="fields">
          <div className="grid-3">
            <Field label="Name">
              <input value={v("network.name")} onChange={(e) => set("network.name", e.target.value)} />
            </Field>
            <Field label="Proxy-Weiterleitung" hint="Gilt für neu gestartete Services">
              <select value={v("network.proxy")} onChange={(e) => set("network.proxy", e.target.value)}>
                <option value="VELOCITY">Velocity (modern, signiert)</option>
                <option value="BUNGEECORD">BungeeCord (mit NexoNet-Guard)</option>
              </select>
            </Field>
            <Field label="Spielerlimit im Netzwerk">
              <input type="number" min={1} value={v("network.maxPlayers")} onChange={(e) => set("network.maxPlayers", e.target.value)} />
            </Field>
          </div>
          <Check checked={bool("network.globalPlayerCount")} onChange={(c) => set("network.globalPlayerCount", String(c))} label="Gemeinsame Spielerzahl" hint="Alle Proxies zeigen in der Serverliste die Spieler des ganzen Netzwerks." />
          <Check checked={bool("network.hubCommand")} onChange={(c) => set("network.hubCommand", String(c))} label="/hub und /lobby" hint="Spieler kommen mit /hub zurück in eine Lobby." />
        </div>
      </div>

      <div className="form-block">
        <div className="explain">
          <h2>Texte</h2>
          <p>
            MiniMessage-Format, z. B. <code>&lt;yellow&gt;</code>, <code>&lt;bold&gt;</code>, <code>&lt;#e3b23c&gt;</code>.
          </p>
        </div>
        <div className="fields">
          <Field label="Serverliste (MOTD)">
            <input value={v("network.motd")} onChange={(e) => set("network.motd", e.target.value)} />
          </Field>
          <Field label="Zweite Zeile">
            <input value={v("network.motdSecondLine")} onChange={(e) => set("network.motdSecondLine", e.target.value)} />
          </Field>
          <div>
            <MiniPreview text={v("network.motd")} />
            {v("network.motdSecondLine") && <MiniPreview text={v("network.motdSecondLine")} />}
          </div>
          <div className="grid-2">
            <Field label="Serverliste bei Wartung">
              <input value={v("network.maintenanceMotd")} onChange={(e) => set("network.maintenanceMotd", e.target.value)} />
            </Field>
            <Field label="Nachricht bei Wartung">
              <input value={v("network.maintenanceKick")} onChange={(e) => set("network.maintenanceKick", e.target.value)} />
            </Field>
            <Field label="Nachricht wenn voll">
              <input value={v("network.fullKick")} onChange={(e) => set("network.fullKick", e.target.value)} />
            </Field>
            <Field label="Nachricht ohne Lobby">
              <input value={v("network.noFallbackKick")} onChange={(e) => set("network.noFallbackKick", e.target.value)} />
            </Field>
          </div>
        </div>
      </div>

      <div className="form-block">
        <div className="explain">
          <h2>Sicherheit</h2>
          <p>Anmeldung im Panel und die Geheimnisse zwischen Proxy und Servern.</p>
        </div>
        <div className="fields">
          <div className="grid-2">
            <Field label="Sitzungsdauer (Stunden)" hint="Ohne Aktivität wird man danach abgemeldet.">
              <input type="number" min={1} max={720} value={v("security.sessionHours")} onChange={(e) => set("security.sessionHours", e.target.value)} />
            </Field>
          </div>
          <Check checked={bool("security.require2fa")} onChange={(c) => set("security.require2fa", String(c))} label="Zwei-Faktor-Anmeldung für alle verlangen" hint="Wer noch keine hat, muss sie beim nächsten Login einrichten." />
          <div>
            <button
              className="btn"
              onClick={async () => {
                if (!(await confirm({ title: "Proxy-Secrets erneuern?", text: "Forwarding-Secret und Guard-Token werden neu erzeugt. Danach müssen alle Services neu starten, sonst lassen Server keine Spieler mehr herein.", confirm: "Erneuern", danger: true }))) return;
                try {
                  await api.post("/api/settings/rotate-secrets");
                  toast("Secrets erneuert – jetzt alle Services neu starten");
                } catch (e) {
                  fail(e);
                }
              }}
            >
              Proxy-Secrets erneuern
            </button>
          </div>
        </div>
      </div>

      <div className="form-block">
        <div className="explain">
          <h2>Minecraft-EULA</h2>
          <p>Server starten erst, wenn du der EULA von Mojang zustimmst.</p>
        </div>
        <div className="fields">
          {v("minecraft.eulaAccepted") !== "true" && <Notice>Noch nicht akzeptiert – Server (außer Proxies) starten nicht.</Notice>}
          <Check
            checked={v("minecraft.eulaAccepted") === "true"}
            onChange={eula}
            label={
              <>
                Ich akzeptiere die{" "}
                <a href="https://aka.ms/MinecraftEULA" target="_blank" rel="noreferrer">
                  Minecraft-EULA
                </a>
              </>
            }
          />
        </div>
      </div>

      <div className="form-block">
        <div className="explain">
          <h2>Auto-Scaler</h2>
          <p>Zum Beispiel für Wartungsarbeiten anhalten.</p>
        </div>
        <div className="fields">
          <Check
            checked={paused}
            onChange={async (p) => {
              try {
                await api.post("/api/autoscaler", { paused: p });
                setPaused(p);
                toast(p ? "Auto-Scaler angehalten" : "Auto-Scaler läuft wieder");
              } catch (e) {
                fail(e);
              }
            }}
            label="Auto-Scaler anhalten"
            hint="Es werden keine Services mehr automatisch gestartet oder gestoppt."
          />
        </div>
      </div>

      <div className="form-block">
        <div className="explain">
          <h2>Updates</h2>
          <p>NexoNet sucht alle 6 Stunden auf GitHub nach einer neuen Version und bietet sie Admins beim Öffnen des Panels an.</p>
        </div>
        <div className="fields">
          {update && (
            <table className="table">
              <tbody>
                <tr>
                  <td className="muted">Installiert</td>
                  <td>{update.current}</td>
                </tr>
                <tr>
                  <td className="muted">Neueste Version</td>
                  <td>
                    {update.latest ?? "–"}
                    {update.available && (
                      <span className="tag yellow" style={{ marginLeft: 8 }}>
                        Update verfügbar
                      </span>
                    )}
                  </td>
                </tr>
                <tr>
                  <td className="muted">Zuletzt geprüft</td>
                  <td>{update.checkedAt ? relTime(update.checkedAt) : "noch nie"}</td>
                </tr>
              </tbody>
            </table>
          )}
          {update?.error && <Notice kind="error">{update.error}</Notice>}
          {update?.blocker && <Notice>{update.blocker}</Notice>}
          <Check
            checked={v("updates.check") !== "false"}
            onChange={(c) => set("updates.check", String(c))}
            label="Automatisch nach Updates suchen"
            hint="Gilt nach dem Speichern."
          />
          <div className="row">
            <button
              className="btn"
              onClick={async () => {
                try {
                  const result = await api.post<UpdateInfo>("/api/system/update/check");
                  setUpdate(result);
                  toast(result.available ? `NexoNet ${result.latest} ist verfügbar` : `NexoNet ${result.current} ist aktuell`);
                } catch (e) {
                  fail(e);
                }
              }}
            >
              Jetzt prüfen
            </button>
            {update?.available && !update.blocker && (
              <button className="btn primary" onClick={() => window.dispatchEvent(new Event(OPEN_UPDATE_EVENT))}>
                NexoNet {update.latest} installieren
              </button>
            )}
          </div>
        </div>
      </div>

      <div className="form-block">
        <div className="explain">
          <h2>Diese Node</h2>
          <p>Steht in config.json im NexoNet-Ordner und gilt nach einem Neustart.</p>
        </div>
        <div className="fields">
          <table className="table">
            <tbody>
              <tr><td className="muted">Name</td><td>{data.node.name}</td></tr>
              <tr><td className="muted">Panel-Port</td><td>{data.node.webPort}</td></tr>
              <tr><td className="muted">Cluster-Port</td><td>{data.node.clusterPort}</td></tr>
              <tr><td className="muted">Proxies binden an</td><td className="mono">{data.node.publicHost}</td></tr>
              <tr><td className="muted">Server binden an</td><td className="mono">{data.node.internalHost}</td></tr>
              <tr><td className="muted">Services laufen als</td><td>{data.node.runAsUser || <span className="faint">derselbe Benutzer wie NexoNet</span>}</td></tr>
              <tr><td className="muted">Datenordner</td><td className="mono small">{data.node.dataDir}</td></tr>
            </tbody>
          </table>
        </div>
      </div>
    </>
  );
}
