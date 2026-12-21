import { useEffect, useState } from "react";
import { Link } from "react-router-dom";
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

type CommandMode = "ALL" | "PERMISSION" | "NOBODY";
interface CommandRule {
  command: string;
  mode: CommandMode;
}

interface MailRecipient {
  id: number;
  username: string;
  email: string;
  disabled: boolean;
}

interface MaintenancePlan {
  enabled: boolean;
  mode: "once" | "weekly";
  date: string;
  start: string;
  end: string;
  zone: string;
  days: number[];
  warningMinutes: number;
}

function MaintenanceEditor({ value, onChange }: { value: string; onChange: (value: string) => void }) {
  const defaults: MaintenancePlan = { enabled: false, mode: "once", date: "", start: "02:00", end: "03:00",
    zone: "Europe/Berlin", days: [1], warningMinutes: 10 };
  let plan: MaintenancePlan;
  try {
    plan = { ...defaults, ...JSON.parse(value) };
  } catch {
    return <Notice kind="error">Der gespeicherte Wartungsplan ist ungültig.</Notice>;
  }
  const update = (patch: Partial<MaintenancePlan>) => onChange(JSON.stringify({ ...plan, ...patch }));
  return (
    <>
      <Check checked={plan.enabled} onChange={(enabled) => update({ enabled })} label="Wartungsplan aktivieren"
        hint="Gilt für alle Proxies. Bereits aktive manuelle Task-Wartungen bleiben nach Ablauf bestehen." />
      {plan.enabled && <>
        <div className="grid-3">
          <Field label="Wiederholung"><select value={plan.mode} onChange={(e) => update({ mode: e.target.value as MaintenancePlan["mode"] })}>
            <option value="once">Einmalig</option><option value="weekly">Wöchentlich</option>
          </select></Field>
          {plan.mode === "once" && <Field label="Datum"><input type="date" value={plan.date} onChange={(e) => update({ date: e.target.value })} /></Field>}
          <Field label="Zeitzone" hint="IANA-Name, z. B. Europe/Berlin"><input value={plan.zone} onChange={(e) => update({ zone: e.target.value })} /></Field>
          <Field label="Beginn"><input type="time" value={plan.start} onChange={(e) => update({ start: e.target.value })} /></Field>
          <Field label="Ende" hint="Vor Beginn bedeutet am nächsten Tag"><input type="time" value={plan.end} onChange={(e) => update({ end: e.target.value })} /></Field>
          <Field label="Vorwarnung in Minuten" hint="0 deaktiviert die Nachricht"><input type="number" min={0} max={1440} value={plan.warningMinutes} onChange={(e) => update({ warningMinutes: Number(e.target.value) })} /></Field>
        </div>
        {plan.mode === "weekly" && <div className="row">
          {["Mo", "Di", "Mi", "Do", "Fr", "Sa", "So"].map((day, i) =>
            <Check key={day} label={day} checked={plan.days.includes(i + 1)}
              onChange={(on) => update({ days: on ? [...plan.days, i + 1] : plan.days.filter((d) => d !== i + 1) })} />)}
        </div>}
        <p className="muted small">Zum Beginn werden Spieler ohne Wartungsberechtigung getrennt; die Vorwarnung geht an verbundene Proxies. Die Zeiten gelten auch nach einem Head-Neustart.</p>
      </>}
    </>
  );
}

const MAIL_EVENTS = [
  ["crash", "Server abgestürzt"],
  ["crashloop", "Mehrere Abstürze hintereinander"],
  ["node", "Node getrennt"],
  ["maintenance", "Wartung an oder aus"],
  ["punish", "Bans und Mutes"],
  ["pending", "Rang-Änderung aus dem Spiel wartet"],
  ["update", "Neue NexoNet-Version"],
] as const;

const SUGGESTED: CommandRule[] = [
  { command: "server", mode: "PERMISSION" },
  { command: "send", mode: "PERMISSION" },
  { command: "glist", mode: "PERMISSION" },
  { command: "velocity", mode: "PERMISSION" },
  { command: "plugins", mode: "PERMISSION" },
  { command: "pl", mode: "PERMISSION" },
  { command: "version", mode: "PERMISSION" },
  { command: "ver", mode: "PERMISSION" },
];

function parseRules(json: string): CommandRule[] {
  try {
    const parsed = JSON.parse(json || "[]");
    return Array.isArray(parsed) ? parsed : [];
  } catch {
    return [];
  }
}

/** Which commands players may use on the proxies (and, because they pass the proxy, on the servers). */
function CommandRules({ value, onChange }: { value: string; onChange: (json: string) => void }) {
  const rules = parseRules(value);
  const [known, setKnown] = useState<string[]>([]);
  useEffect(() => {
    api.get<{ known: string[] }>("/api/network/commands").then((r) => setKnown(r.known)).catch(() => undefined);
  }, []);
  const update = (next: CommandRule[]) => onChange(JSON.stringify(next));
  const setRule = (index: number, patch: Partial<CommandRule>) => update(rules.map((r, i) => (i === index ? { ...r, ...patch } : r)));
  const missing = SUGGESTED.filter((s) => !rules.some((r) => r.command === s.command));

  return (
    <>
      {rules.length > 0 && (
        <div className="table-wrap">
          <table className="table perm-table">
            <thead>
              <tr>
                <th>Befehl</th>
                <th style={{ width: 210 }}>Wer darf ihn benutzen</th>
                <th>Benötigtes Recht</th>
                <th style={{ width: 40 }} />
              </tr>
            </thead>
            <tbody>
              {rules.map((rule, index) => (
                <tr key={index}>
                  <td>
                    <div className="row" style={{ gap: 4, flexWrap: "nowrap" }}>
                      <span className="mono muted">/</span>
                      <input
                        className="mono"
                        list="proxy-commands"
                        value={rule.command}
                        placeholder="server"
                        onChange={(e) => setRule(index, { command: e.target.value.replace(/^\/+/, "").toLowerCase().replace(/\s/g, "") })}
                      />
                    </div>
                  </td>
                  <td>
                    <select value={rule.mode} onChange={(e) => setRule(index, { mode: e.target.value as CommandMode })}>
                      <option value="ALL">Alle Spieler</option>
                      <option value="PERMISSION">Nur mit Recht</option>
                      <option value="NOBODY">Kein Spieler</option>
                    </select>
                  </td>
                  <td className="mono small">
                    {rule.mode === "PERMISSION" ? `nexonet.command.${rule.command || "…"}` : <span className="faint">–</span>}
                  </td>
                  <td>
                    <button className="btn ghost small icon" aria-label="Entfernen" onClick={() => update(rules.filter((_, i) => i !== index))}>
                      ✕
                    </button>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      <datalist id="proxy-commands">
        {known.map((c) => (
          <option key={c} value={c} />
        ))}
      </datalist>
      <div className="row">
        <button className="btn small" onClick={() => update([...rules, { command: "", mode: "PERMISSION" }])}>
          Befehl hinzufügen
        </button>
        {missing.length > 0 && (
          <button className="btn small ghost" onClick={() => update([...rules, ...missing])}>
            Übliche Befehle sperren ({missing.map((m) => "/" + m.command).join(", ")})
          </button>
        )}
      </div>
    </>
  );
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
  const [recipients, setRecipients] = useState<MailRecipient[]>([]);
  const [mailPassword, setMailPassword] = useState("");
  const [clearMailPassword, setClearMailPassword] = useState(false);
  const [testEmail, setTestEmail] = useState("");
  const { toast, fail, confirm } = useFeedback();

  const load = async () => {
    const result = await api.get<SettingsData>("/api/settings");
    setData(result);
    const strings: Record<string, string> = {};
    Object.entries(result.values).forEach(([k, v]) => (strings[k] = String(v)));
    setValues(strings);
    setRecipients(await api.get<MailRecipient[]>("/api/settings/mail/recipients"));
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

  const saveValues = async () => {
    const body = { ...values };
    delete body["minecraft.eulaAccepted"];
    delete body["mail.passwordSet"];
    if (clearMailPassword || mailPassword) body["mail.password"] = clearMailPassword ? "" : mailPassword;
    if (body["network.commandRules"] !== undefined) {
      body["network.commandRules"] = JSON.stringify(parseRules(body["network.commandRules"]).filter((r) => r.command.trim()));
    }
    await api.put("/api/settings", body);
    if (clearMailPassword || mailPassword) {
      setMailPassword("");
      setValues((current) => ({ ...current, "mail.passwordSet": String(!clearMailPassword) }));
      setClearMailPassword(false);
    }
  };

  const save = async () => {
    try {
      await saveValues();
      toast("Einstellungen gespeichert – Proxies übernehmen sie sofort");
    } catch (e) {
      fail(e);
    }
  };

  const testMail = async () => {
    try {
      await saveValues();
      await api.post("/api/settings/mail/test", { email: testEmail });
      toast("Test-E-Mail versendet");
    } catch (e) {
      fail(e);
    }
  };

  const testNotify = async () => {
    try {
      // The test uses the saved webhook – save first so a freshly pasted address is used.
      await api.put("/api/settings", { "notify.discordWebhook": v("notify.discordWebhook").trim() });
      await api.post("/api/settings/notify/test");
      toast("Testnachricht gesendet – schau in deinen Discord-Kanal");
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
          <h2>Wartungsplan</h2>
          <p>Netzwerkweit einmalig oder wöchentlich Wartungszeiten planen.</p>
        </div>
        <div className="fields">
          <MaintenanceEditor value={v("network.maintenanceSchedule")} onChange={(value) => set("network.maintenanceSchedule", value)} />
        </div>
      </div>

      <div className="form-block">
        <div className="explain"><h2>Cluster-Adresse</h2><p>Unabhängig von der Panel-Adresse für neue Worker-Befehle.</p></div>
        <div className="fields">
          <Field label="Öffentliche Cluster-Adresse" hint="z. B. wss://cluster.example.de. Ohne Port gelten 443 für WSS und 80 für WS. WSS benötigt einen TLS-Reverse-Proxy; WS erfordert eine ausdrückliche Freigabe und ein geschütztes VPN. Leer: Vorschlag aus Panel-Host und Cluster-Port. Diese Einstellung öffnet keine Ports und ändert keinen Listener.">
            <input value={v("cluster.advertisedAddress")} onChange={(e) => set("cluster.advertisedAddress", e.target.value)} placeholder="wss://cluster.example.de" />
          </Field>
        </div>
      </div>

      <div className="form-block">
        <div className="explain">
          <h2>Benachrichtigungen</h2>
          <p>
            NexoNet schreibt in einen Discord-Kanal, wenn etwas passiert. In Discord: Kanal-Einstellungen → Integrationen
            → Webhooks → Neuer Webhook → URL kopieren.
          </p>
          <p>Niemand wird erwähnt; dieselbe Meldung kommt höchstens einmal pro Minute.</p>
        </div>
        <div className="fields">
          <Field label="Discord-Webhook">
            <div className="row" style={{ flexWrap: "nowrap" }}>
              <input
                type="password"
                autoComplete="off"
                placeholder="https://discord.com/api/webhooks/…"
                value={v("notify.discordWebhook")}
                onChange={(e) => set("notify.discordWebhook", e.target.value)}
              />
              <button className="btn" disabled={!v("notify.discordWebhook").trim()} onClick={testNotify}>
                Testnachricht
              </button>
            </div>
          </Field>
          <div className="notify-kinds">
            {(
              [
                ["crash", "Server abgestürzt"],
                ["crashloop", "Mehrere Abstürze hintereinander"],
                ["node", "Node getrennt"],
                ["maintenance", "Wartung an oder aus"],
                ["punish", "Bans und Mutes"],
                ["pending", "Rang-Änderung aus dem Spiel wartet"],
                ["update", "Neue NexoNet-Version"],
              ] as const
            ).map(([kind, label]) => (
              <Check
                key={kind}
                checked={v(`notify.on.${kind}`) !== "false"}
                onChange={(c) => set(`notify.on.${kind}`, String(c))}
                label={label}
              />
            ))}
          </div>
        </div>
      </div>

      <div className="form-block">
        <div className="explain">
          <h2>E-Mail</h2>
          <p>SMTP für Einladungen, Passwort-Wiederherstellung und ausgewählte Netzwerkereignisse. Deaktivieren schaltet den gesamten Versand ab.</p>
          <p>Ereignis-Mails können Informationen über das gesamte Netzwerk enthalten. Wähle nur vertrauenswürdige Empfänger.</p>
        </div>
        <div className="fields">
          <Check checked={bool("mail.enabled")} onChange={(c) => set("mail.enabled", String(c))} label="E-Mail-Dienst aktivieren" />
          <div className="grid-2">
            <Field label="SMTP-Server"><input value={v("mail.host")} onChange={(e) => set("mail.host", e.target.value)} placeholder="smtp.example.com" /></Field>
            <Field label="Port"><input type="number" min={1} max={65535} value={v("mail.port")} onChange={(e) => set("mail.port", e.target.value)} /></Field>
            <Field label="Verschlüsselung"><select value={v("mail.security")} onChange={(e) => set("mail.security", e.target.value)}><option value="STARTTLS">STARTTLS</option><option value="TLS">TLS</option></select></Field>
            <Field label="Absenderadresse"><input type="email" value={v("mail.from")} onChange={(e) => set("mail.from", e.target.value)} /></Field>
            <Field label="SMTP-Benutzername"><input value={v("mail.username")} onChange={(e) => set("mail.username", e.target.value)} autoComplete="off" /></Field>
            <Field label="SMTP-Passwort" hint={bool("mail.passwordSet") ? "Gespeichert; leer lassen, um es zu behalten." : "Optional, abhängig vom SMTP-Anbieter."}>
              <input type="password" value={mailPassword} disabled={clearMailPassword} onChange={(e) => setMailPassword(e.target.value)} autoComplete="new-password" />
            </Field>
          </div>
          {bool("mail.passwordSet") && <Check checked={clearMailPassword} onChange={setClearMailPassword} label="Gespeichertes SMTP-Passwort löschen" />}
          <Field label="Öffentliche Panel-Adresse" hint="HTTPS-Adresse ohne Pfad, z. B. https://panel.example.com; wird für Passwort-Links benötigt.">
            <input type="url" value={v("mail.publicUrl")} onChange={(e) => set("mail.publicUrl", e.target.value)} placeholder="https://panel.example.com" />
          </Field>
          <Field label="Test-E-Mail" hint="Speichert die Einstellungen und sendet eine Testnachricht.">
            <div className="row" style={{ flexWrap: "nowrap" }}>
              <input type="email" value={testEmail} onChange={(e) => setTestEmail(e.target.value)} placeholder="name@example.com" />
              <button className="btn" disabled={!bool("mail.enabled") || !testEmail.trim()} onClick={testMail}>Test senden</button>
            </div>
          </Field>
          <div className="field">
            <span className="label">Empfänger für Ereignisse</span>
            {recipients.map((recipient) => {
              const selected: number[] = JSON.parse(v("mail.recipients") || "[]");
              return <Check key={recipient.id} checked={selected.includes(recipient.id)} disabled={recipient.disabled || !recipient.email}
                onChange={(on) => set("mail.recipients", JSON.stringify(on ? [...selected, recipient.id] : selected.filter((id) => id !== recipient.id)))}
                label={recipient.username} hint={recipient.disabled ? "Konto deaktiviert" : recipient.email || "Keine E-Mail-Adresse hinterlegt"} />;
            })}
          </div>
          <div className="notify-kinds">
            {MAIL_EVENTS.map(([kind, label]) => <Check key={kind} checked={bool(`mail.on.${kind}`)}
              onChange={(c) => set(`mail.on.${kind}`, String(c))} label={label} />)}
          </div>
        </div>
      </div>

      <div className="form-block">
        <div className="explain">
          <h2>Proxy-Befehle</h2>
          <p>
            Wer welche Befehle benutzen darf, z. B. <code>/server</code> nur fürs Team. Die Proxies prüfen jeden Befehl,
            bevor er weitergeht – Regeln gelten also auch für Befehle der Server wie <code>/plugins</code>.
          </p>
          <p>
            „Nur mit Recht“ heißt: Der Spieler braucht <code>nexonet.command.&lt;befehl&gt;</code>, das du unter{" "}
            <Link to="/ranks">Ränge</Link> vergibst. Gesperrte Befehle tauchen auch nicht mehr in der Tab-Vervollständigung auf.
            Befehle ohne Regel bleiben wie bisher.
          </p>
        </div>
        <div className="fields">
          <CommandRules value={v("network.commandRules")} onChange={(json) => set("network.commandRules", json)} />
          <Field label="Nachricht bei gesperrtem Befehl">
            <input value={v("network.commandDenied")} onChange={(e) => set("network.commandDenied", e.target.value)} />
          </Field>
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
