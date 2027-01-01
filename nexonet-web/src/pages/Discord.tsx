import { useEffect, useRef, useState } from "react";
import { useSearchParams } from "react-router-dom";
import DiscordBot, { type BotTab } from "./DiscordBot";
import { api, enc, type RanksOverview } from "../api";
import { dateTime } from "../format";
import { Check, Empty, Field, Lamp, Loading, Notice, PageHeader, Tabs, useFeedback, useLoad } from "../ui";

type Tab = "connection" | BotTab;

const TABS: { id: Tab; label: string }[] = [
  { id: "connection", label: "Verbindung" },
  { id: "features", label: "Funktionen" },
  { id: "welcome", label: "Willkommen" },
  { id: "tickets", label: "Tickets" },
  { id: "roles", label: "Rollen-Menüs" },
  { id: "commands", label: "Befehle" },
  { id: "messages", label: "Nachrichten" },
  { id: "history", label: "Ticket-Verlauf" },
];

type Direction = "TO_DISCORD" | "FROM_DISCORD" | "BOTH";

interface Mapping {
  group: string;
  role: string;
  direction: Direction;
}

interface DiscordStatus {
  enabled: boolean;
  tokenSet: boolean;
  connected: boolean;
  state: string;
  bot: string;
  guild: string;
  guildName: string;
  membersIntent: boolean;
  contentIntent?: boolean;
  commandRegistered: boolean;
  statusChannel: string;
  mappings: Mapping[];
  lastError: string;
  links: number;
}

interface Role {
  id: string;
  name: string;
  color: number;
}

interface Channel {
  id: string;
  name: string;
  type: "text" | "category";
  parent: string;
}

interface Link {
  uuid: string;
  name: string;
  discordId: string;
  discordName: string;
  linkedAt: number;
}

const DIRECTIONS: { id: Direction; label: string }[] = [
  { id: "TO_DISCORD", label: "Rang → Rolle" },
  { id: "FROM_DISCORD", label: "Rolle → Rang" },
  { id: "BOTH", label: "Beide Richtungen" },
];

/** Discord bot: token, server, status channel, rank ↔ role pairs and linked players. */
export default function DiscordPage() {
  const status = useLoad(() => api.get<DiscordStatus>("/api/discord"));
  const ranks = useLoad(() => api.get<RanksOverview>("/api/ranks").catch(() => null));
  const links = useLoad(() => api.get<Link[]>("/api/discord/links"));
  const { toast, fail, confirm } = useFeedback();
  const [params, setParams] = useSearchParams();
  const tab = (TABS.some((t) => t.id === params.get("tab")) ? params.get("tab") : "connection") as Tab;
  const [token, setToken] = useState("");
  const [guild, setGuild] = useState("");
  const [channel, setChannel] = useState("");
  const [enabled, setEnabled] = useState(false);
  const [mappings, setMappings] = useState<Mapping[]>([]);
  const [roles, setRoles] = useState<Role[] | null>(null);
  const [channels, setChannels] = useState<Channel[] | null>(null);
  const [busy, setBusy] = useState(false);

  const s = status.data;
  const savedGuild = s?.guild;
  const connected = !!s?.connected;

  // the form takes the saved values once; later reloads only update the status line
  const filled = useRef(false);
  useEffect(() => {
    if (!s || filled.current) return;
    filled.current = true;
    setGuild(s.guild);
    setChannel(s.statusChannel);
    setEnabled(s.enabled);
    setMappings(s.mappings);
  }, [s]);

  // roles and channels come from Discord once the bot is connected
  useEffect(() => {
    if (!connected) return;
    api.get<Role[]>("/api/discord/roles").then(setRoles).catch(() => setRoles(null));
    api.get<Channel[]>("/api/discord/channels").then(setChannels).catch(() => setChannels(null));
  }, [connected, savedGuild]);

  // the connection comes up in the background: look again while it is on its way
  const waiting = !!s && s.enabled && s.tokenSet && !s.connected;
  const reload = status.reload;
  useEffect(() => {
    if (!waiting) return;
    const timer = window.setInterval(() => void reload(), 3000);
    return () => window.clearInterval(timer);
  }, [waiting, reload]);

  const save = async () => {
    setBusy(true);
    try {
      const next = await api.put<DiscordStatus>("/api/discord", { token, guild, statusChannel: channel, enabled, mappings });
      status.setData(next);
      setToken("");
      toast("Discord-Einstellungen gespeichert");
    } catch (e) {
      fail(e);
    } finally {
      setBusy(false);
    }
  };

  const removeToken = async () => {
    if (!(await confirm({
      title: "Bot-Token entfernen?",
      text: "NexoNet trennt die Verbindung zum Bot. Verknüpfungen und Rollen-Zuordnungen bleiben gespeichert.",
      confirm: "Entfernen",
      danger: true,
    }))) return;
    try {
      status.setData(await api.del<DiscordStatus>("/api/discord/token"));
      toast("Bot-Token entfernt");
    } catch (e) {
      fail(e);
    }
  };

  const unlink = async (link: Link) => {
    if (!(await confirm({
      title: `Verknüpfung von ${link.name} lösen?`,
      text: "Ränge, die nur über eine Discord-Rolle kamen, werden entfernt. Die Discord-Rollen bleiben, wie sie sind.",
      confirm: "Lösen",
      danger: true,
    }))) return;
    try {
      await api.del(`/api/discord/links/${enc(link.uuid)}`);
      links.setData((links.data ?? []).filter((l) => l.uuid !== link.uuid));
      toast(`Verknüpfung von ${link.name} gelöst`);
    } catch (e) {
      fail(e);
    }
  };

  const groups = ranks.data?.groups.map((g) => g.name) ?? [];
  const change = (index: number, patch: Partial<Mapping>) =>
    setMappings((list) => list.map((m, i) => (i === index ? { ...m, ...patch } : m)));

  if (status.loading && !s) return <Loading />;
  if (status.error) return <Notice kind="error">{status.error}</Notice>;
  if (!s) return null;

  const lamp = !s.enabled ? "off" : s.connected ? "green" : s.tokenSet ? "yellow" : "red";

  return (
    <>
      <PageHeader title="Discord" sub="Verbindung, Ränge und Verknüpfung – dazu Willkommen, Tickets, Rollen-Menüs, eigene Befehle und Nachrichten des Bots." />

      <div className="panel" style={{ padding: 14, marginBottom: 20 }}>
        <div className="row">
          <Lamp color={lamp} blink={waiting} />
          <strong>{s.connected ? `Verbunden als ${s.bot}` : s.state}</strong>
          {s.guildName && <span className="muted">Server: {s.guildName}</span>}
          {s.connected && <span className="muted">{s.commandRegistered ? "/mc-verify ist angelegt" : "/mc-verify fehlt noch"}</span>}
          <span className="muted">{s.links} verknüpfte Spieler</span>
        </div>
        {s.connected && !s.membersIntent && (
          <p className="muted small" style={{ marginBottom: 0 }}>
            Im Developer Portal ist „Server Members Intent“ aus. Alles funktioniert, Rollen-Änderungen in Discord
            kommen dann aber erst bei der nächsten Abfrage (alle fünf Minuten) im Spiel an.
          </p>
        )}
        {s.lastError && <Notice kind="error">{s.lastError}</Notice>}
      </div>

      <Tabs<Tab> tabs={TABS} value={tab} onChange={(id) => setParams(id === "connection" ? {} : { tab: id }, { replace: true })} />

      {tab !== "connection" ? (
        <DiscordBot tab={tab} connected={s.connected} membersIntent={s.membersIntent} contentIntent={s.contentIntent ?? true}
          guild={{ roles, channels, guildName: s.guildName, botName: s.bot }} />
      ) : (
      <>

      <div className="form-block">
        <div className="explain">
          <h2>Bot</h2>
          <p>Dein vorhandener Bot reicht. NexoNet legt nur /mc-verify und deine eigenen Befehle an; andere Befehle des Bots bleiben, wie sie sind.</p>
          <p>Einladen mit den Scopes „bot“ und „applications.commands“ und den Rechten „Rollen verwalten“, „Kanäle verwalten“ (für Tickets), „Nachrichten senden“, „Links einbetten“, „Dateien anhängen“ und „Nachrichtenverlauf lesen“. Die Bot-Rolle muss über den Rollen stehen, die er vergeben soll.</p>
        </div>
        <div className="fields">
          <Check checked={enabled} onChange={setEnabled} label="Discord-Verbindung aktiv" />
          <Field label="Bot-Token" hint={s.tokenSet ? "Gespeichert. Nur ausfüllen, um ihn zu ersetzen." : "Developer Portal → Bot → Reset Token"}>
            <input type="password" value={token} onChange={(e) => setToken(e.target.value)} autoComplete="off"
              placeholder={s.tokenSet ? "••••••••••••••••" : ""} />
          </Field>
          <Field label="Server-ID" hint="Rechtsklick auf den Server → Server-ID kopieren (Entwicklermodus an)">
            <input value={guild} onChange={(e) => setGuild(e.target.value.trim())} inputMode="numeric" />
          </Field>
          {s.tokenSet && (
            <div><button type="button" className="btn small ghost" onClick={() => void removeToken()}>Bot-Token entfernen</button></div>
          )}
        </div>
      </div>

      <div className="form-block">
        <div className="explain">
          <h2>Verifizieren</h2>
          <p>In Discord <code>/mc-verify</code> – nur der Spieler sieht die Antwort mit seinem Code. Im Spiel dann <code>/dc-verify CODE</code>. Der Code gilt 5 Minuten und nur einmal.</p>
          <p>Ein Discord-Konto gehört zu genau einem Minecraft-Konto. Eine neue Verknüpfung ersetzt die alte.</p>
        </div>
        <div className="fields">
          {(links.data ?? []).length === 0 ? (
            <Empty title="Noch niemand verknüpft" />
          ) : (
            <div className="table-wrap">
              <table className="table">
                <thead><tr><th>Spieler</th><th>Discord</th><th>Seit</th><th /></tr></thead>
                <tbody>
                  {(links.data ?? []).map((link) => (
                    <tr key={link.uuid}>
                      <td>{link.name}</td>
                      <td>{link.discordName}</td>
                      <td>{dateTime(link.linkedAt)}</td>
                      <td className="actions">
                        <button className="btn small ghost" onClick={() => void unlink(link)}>Lösen</button>
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
        </div>
      </div>

      <div className="form-block">
        <div className="explain">
          <h2>Ränge und Rollen</h2>
          <p>Übertragen wird nur, was sich ändert. Rollen, die du in Discord von Hand gibst oder nimmst, bleiben so – auch wenn der Spieler den Rang im Spiel nicht hat.</p>
          <p><strong>Rang → Rolle:</strong> Bekommt jemand den Rang im Spiel, bekommt er die Rolle; verliert er ihn, geht die Rolle. Geerbte Ränge zählen nicht.</p>
          <p><strong>Rolle → Rang:</strong> Bekommt jemand die Rolle, bekommt er den Rang. Geht die Rolle, wird nur ein so vergebener Rang wieder entfernt.</p>
          <p><strong>Beide Richtungen:</strong> Jede Änderung auf einer Seite wird auf die andere übertragen.</p>
        </div>
        <div className="fields">
          {!s.connected && <p className="muted small">Rollen lassen sich auswählen, sobald der Bot verbunden ist.</p>}
          {mappings.map((m, i) => (
            <div key={i} className="mapping-row">
              <select aria-label="Rang" value={m.group} onChange={(e) => change(i, { group: e.target.value })}>
                {!groups.includes(m.group) && <option value={m.group}>{m.group || "Rang wählen"}</option>}
                {groups.map((g) => <option key={g} value={g}>{g}</option>)}
              </select>
              <select aria-label="Richtung" value={m.direction} onChange={(e) => change(i, { direction: e.target.value as Direction })}>
                {DIRECTIONS.map((d) => <option key={d.id} value={d.id}>{d.label}</option>)}
              </select>
              {roles ? (
                <select aria-label="Discord-Rolle" value={m.role} onChange={(e) => change(i, { role: e.target.value })}>
                  {!roles.some((r) => r.id === m.role) && <option value={m.role}>{m.role ? `Rolle ${m.role}` : "Rolle wählen"}</option>}
                  {roles.map((r) => <option key={r.id} value={r.id}>@{r.name}</option>)}
                </select>
              ) : (
                <input aria-label="Rollen-ID" placeholder="Rollen-ID" value={m.role} inputMode="numeric"
                  onChange={(e) => change(i, { role: e.target.value.trim() })} />
              )}
              <button type="button" className="btn small ghost" onClick={() => setMappings((list) => list.filter((_, j) => j !== i))}>
                Entfernen
              </button>
            </div>
          ))}
          <div>
            <button type="button" className="btn small" onClick={() =>
              setMappings((list) => [...list, { group: groups[0] ?? "", role: "", direction: "TO_DISCORD" }])}>
              Zuordnung hinzufügen
            </button>
          </div>
        </div>
      </div>

      <div className="form-block">
        <div className="explain">
          <h2>Status-Kanal</h2>
          <p>Eine Nachricht, die jede Minute aktualisiert wird: online oder Wartung, Spielerzahl und die laufenden Server. Wird sie gelöscht, schreibt der Bot eine neue.</p>
        </div>
        <div className="fields">
          <Field label="Kanal" hint="Leer lassen, wenn du keinen Status willst">
            {channels ? (
              <select value={channel} onChange={(e) => setChannel(e.target.value)}>
                <option value="">Kein Status-Kanal</option>
                {!channels.some((c) => c.id === channel) && channel && <option value={channel}>Kanal {channel}</option>}
                {channels.filter((c) => c.type !== "category").map((c) => <option key={c.id} value={c.id}>#{c.name}</option>)}
              </select>
            ) : (
              <input value={channel} onChange={(e) => setChannel(e.target.value.trim())} placeholder="Kanal-ID" inputMode="numeric" />
            )}
          </Field>
        </div>
      </div>

      <div className="row" style={{ marginBottom: 40 }}>
        <button className="btn primary" disabled={busy} onClick={() => void save()}>Speichern</button>
      </div>
      </>
      )}
    </>
  );
}
