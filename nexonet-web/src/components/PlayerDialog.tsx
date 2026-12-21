import { useEffect, useMemo, useState } from "react";
import { Link } from "react-router-dom";
import { api, enc, type Punishment, type RankMember, type RankNode, type RanksOverview, type Service } from "../api";
import { useCan } from "../auth";
import { dateTime, duration, relTime } from "../format";
import { Check, Field, Modal, Tabs, useFeedback, useLoad } from "../ui";

const TASK = "nexonet-task";

export interface PlayerRef {
  uuid: string;
  name: string;
  /** Set while the player is online. */
  server?: string | null;
  proxy?: string | null;
  task?: string | null;
  lastSeen?: number | null;
  lastServer?: string | null;
}

function plain(node: RankNode) {
  return Object.keys(node.contexts ?? {}).length === 0;
}

function isGroup(node: RankNode) {
  return node.key.startsWith("group.") && plain(node) && node.value;
}

function isMeta(node: RankNode) {
  return /^(prefix|suffix|meta|weight|displayname)\./.test(node.key);
}

/** The player's own permissions – everything that is not a rank or a prefix/meta entry. */
export function ownPermissions(member: RankMember | undefined): RankNode[] {
  return (member?.nodes ?? []).filter((n) => !isGroup(n) && !isMeta(n));
}

export function playerGroups(member: RankMember | undefined): RankNode[] {
  return (member?.nodes ?? []).filter(isGroup);
}

/** Small marker for lists: the player has permissions of their own. */
export function OwnPermissionsTag({ member }: { member: RankMember | undefined }) {
  const count = ownPermissions(member).length;
  if (!count) return null;
  return (
    <span className="tag tag-own" title="Hat Rechte, die nicht über einen Rang kommen">
      {count === 1 ? "1 eigenes Recht" : `${count} eigene Rechte`}
    </span>
  );
}

type Tab = "overview" | "ranks" | "permissions" | "punish";

/** Playtime, visits and the Discord link of a player (GET /api/players/{uuid}/profile). */
export interface PlayerProfile {
  uuid: string;
  name?: string;
  firstSeen?: number;
  lastSeen?: number;
  lastServer?: string | null;
  playtime?: number;
  sessions?: number;
  tasks?: { task: string; seconds: number }[];
  discord?: { name: string; id: string; linkedAt: number };
}

export function isActive(p: Punishment) {
  return !p.revokedAt && (!p.expiresAt || p.expiresAt > Date.now());
}

export function untilText(p: Punishment) {
  return p.expiresAt ? `bis ${dateTime(p.expiresAt)}` : "dauerhaft";
}

/** Marker for lists: banned or muted right now. */
export function PunishmentTags({ active }: { active: Punishment[] }) {
  return (
    <>
      {active.map((p) => (
        <span key={p.id} className="tag tag-punish" title={`${p.reason} · ${untilText(p)}`}>
          {p.kind === "ban" ? "gebannt" : "gemutet"}
        </span>
      ))}
    </>
  );
}

const DURATIONS = [
  { label: "Dauerhaft", days: 0 },
  { label: "1 Tag", days: 1 },
  { label: "7 Tage", days: 7 },
  { label: "30 Tage", days: 30 },
  { label: "90 Tage", days: 90 },
];

/** One window to manage a player – online or offline: where they are, ranks, own permissions, move, kick. */
export default function PlayerDialog({
  player,
  targets = [],
  initialTab = "overview",
  onClose,
  onChanged,
}: {
  player: PlayerRef;
  targets?: Service[];
  initialTab?: Tab;
  onClose: () => void;
  onChanged?: () => void;
}) {
  const { can } = useCan();
  const { toast, fail } = useFeedback();
  const [tab, setTab] = useState<Tab>(initialTab);
  const ranks = useLoad(() => (can("ranks.view") ? api.get<RanksOverview>("/api/ranks") : Promise.resolve(null)));
  const history = useLoad(() =>
    can("players.punish") || can("services.view") ? api.get<Punishment[]>(`/api/punishments?uuid=${player.uuid}`) : Promise.resolve(null),
  );
  const profile = useLoad(() => api.get<PlayerProfile>(`/api/players/${player.uuid}/profile`).catch(() => null), [player.uuid]);
  const active = (history.data ?? []).filter(isActive);
  const member = ranks.data?.users.find((u) => u.uuid === player.uuid);
  const online = !!player.server || !!player.proxy;
  const canMove = online && can("services.players", player.task ?? undefined);
  const canManage = can("ranks.manage");

  const save = async (nodes: RankNode[], message: string) => {
    try {
      await api.put(`/api/ranks/users/${player.uuid}`, { name: player.name, nodes });
      toast(message);
      ranks.reload();
      onChanged?.();
    } catch (e) {
      fail(e);
    }
  };

  const groups = playerGroups(member);
  const own = ownPermissions(member);

  return (
    <Modal wide title={<PlayerTitle player={player} online={online} />} onClose={onClose}>
      <Tabs<Tab>
        value={tab}
        onChange={setTab}
        tabs={[
          { id: "overview", label: "Übersicht" },
          { id: "ranks", label: groups.length ? `Ränge (${groups.length})` : "Ränge", hidden: !ranks.data },
          { id: "permissions", label: own.length ? `Eigene Rechte (${own.length})` : "Eigene Rechte", hidden: !ranks.data },
          { id: "punish", label: active.length ? `Strafen (${active.length})` : "Strafen", hidden: !history.data },
        ]}
      />

      {tab === "overview" && (
        <Overview
          player={player}
          online={online}
          canMove={canMove}
          targets={targets}
          groups={ranks.data ? groups : null}
          own={own}
          active={active}
          profile={profile.data}
          punishments={history.data?.length ?? null}
          onTab={setTab}
          onKicked={onClose}
        />
      )}
      {tab === "punish" && history.data && (
        <PunishTab
          player={player}
          history={history.data}
          canPunish={can("players.punish")}
          onChanged={() => {
            history.reload();
            onChanged?.();
          }}
        />
      )}
      {tab === "ranks" && ranks.data && (
        <RanksTab
          key={member?.updatedAt ?? 0}
          member={member}
          overview={ranks.data}
          canManage={canManage}
          onSave={(groupNodes) =>
            save([...(member?.nodes ?? []).filter((n) => !isGroup(n)), ...groupNodes], `Ränge von ${player.name} gespeichert`)
          }
        />
      )}
      {tab === "permissions" && ranks.data && (
        <PermissionsTab
          key={member?.updatedAt ?? 0}
          own={own}
          tasks={ranks.data.tasks}
          canManage={canManage}
          onSave={(permissionNodes) =>
            save(
              [...(member?.nodes ?? []).filter((n) => isGroup(n) || isMeta(n)), ...permissionNodes],
              `Rechte von ${player.name} gespeichert`,
            )
          }
        />
      )}
    </Modal>
  );
}

function PlayerTitle({ player, online }: { player: PlayerRef; online: boolean }) {
  return (
    <span className="player-title">
      <span className={`player-dot${online ? " on" : ""}`} aria-hidden="true" />
      {player.name}
      <span className="player-status">{online ? `online auf ${player.server ?? "…"}` : "offline"}</span>
    </span>
  );
}

function Overview({
  player,
  online,
  canMove,
  targets,
  groups,
  own,
  active,
  profile,
  punishments,
  onTab,
  onKicked,
}: {
  player: PlayerRef;
  online: boolean;
  canMove: boolean;
  targets: Service[];
  groups: RankNode[] | null;
  own: RankNode[];
  active: Punishment[];
  profile: PlayerProfile | null;
  punishments: number | null;
  onTab: (tab: Tab) => void;
  onKicked: () => void;
}) {
  const { toast, fail } = useFeedback();
  const [target, setTarget] = useState("");
  const [reason, setReason] = useState("");

  const move = async () => {
    if (!target) return;
    try {
      await api.post(`/api/players/${player.uuid}/send`, { target });
      toast(`${player.name} → ${target}`);
      setTarget("");
    } catch (e) {
      fail(e);
    }
  };

  const kick = async () => {
    try {
      await api.post(`/api/players/${player.uuid}/kick`, { reason: reason.trim() || "Vom Server geworfen" });
      toast(`${player.name} gekickt`);
      onKicked();
    } catch (e) {
      fail(e);
    }
  };

  const copy = () => {
    navigator.clipboard?.writeText(player.uuid).then(() => toast("UUID kopiert"), () => undefined);
  };

  return (
    <div className="player-overview">
      {active.map((p) => (
        <div key={p.id} className={`punish-banner ${p.kind}`}>
          <strong>{p.kind === "ban" ? "Gebannt" : "Gemutet"}</strong> {untilText(p)} – {p.reason}{" "}
          <button className="linklike small" onClick={() => onTab("punish")}>
            verwalten
          </button>
        </div>
      ))}
      <dl className="facts">
        <dt>Status</dt>
        <dd>
          {online ? (
            <>
              Online auf {player.server ? <Link to={`/services/${enc(player.server)}`}>{player.server}</Link> : "…"}
              {player.proxy && <span className="muted"> über {player.proxy}</span>}
            </>
          ) : (player.lastSeen ?? profile?.lastSeen) ? (
            <>
              Offline – zuletzt {relTime(player.lastSeen ?? profile?.lastSeen)}
              {(player.lastServer ?? profile?.lastServer) && (
                <span className="muted"> auf {player.lastServer ?? profile?.lastServer}</span>
              )}
            </>
          ) : (
            "Offline – noch nicht im Netzwerk gesehen"
          )}
        </dd>
        {groups && (
          <>
            <dt>Ränge</dt>
            <dd>
              <span className="tags">
                {groups.map((n) => (
                  <span className="tag" key={n.key}>
                    {n.key.slice(6)}
                    {n.expiry ? ` · bis ${dateTime(n.expiry * 1000)}` : ""}
                  </span>
                ))}
                {groups.length === 0 && <span className="faint">nur default</span>}
              </span>{" "}
              <button className="linklike small" onClick={() => onTab("ranks")}>
                ändern
              </button>
            </dd>
            <dt>Eigene Rechte</dt>
            <dd>
              {own.length === 0 ? <span className="faint">keine</span> : <span className="tag tag-own">{own.length}</span>}{" "}
              <button className="linklike small" onClick={() => onTab("permissions")}>
                {own.length ? "ansehen" : "festlegen"}
              </button>
            </dd>
          </>
        )}
        {profile && profile.lastSeen != null && (
          <>
            <dt>Spielzeit</dt>
            <dd>
              {profile.playtime ? duration(profile.playtime * 1000) : "noch nicht erfasst"}
              {!!profile.sessions && (
                <span className="muted"> · {profile.sessions} {profile.sessions === 1 ? "Besuch" : "Besuche"}</span>
              )}
              {profile.firstSeen && <span className="muted"> · dabei seit {dateTime(profile.firstSeen)}</span>}
            </dd>
          </>
        )}
        {profile?.tasks && profile.tasks.length > 0 && (
          <>
            <dt>Meiste Zeit</dt>
            <dd>
              <div className="playtime-bars">
                {profile.tasks.slice(0, 5).map((t) => (
                  <div className="playtime-bar" key={t.task}>
                    <span className="playtime-name">{t.task}</span>
                    <span className="playtime-track">
                      <span style={{ width: `${Math.max(3, (t.seconds / profile.tasks![0].seconds) * 100)}%` }} />
                    </span>
                    <span className="playtime-value">{duration(t.seconds * 1000)}</span>
                  </div>
                ))}
              </div>
            </dd>
          </>
        )}
        {profile && (profile.discord || groups) && (
          <>
            <dt>Discord</dt>
            <dd>
              {profile.discord ? (
                <>
                  {profile.discord.name}
                  <span className="muted"> · verknüpft {relTime(profile.discord.linkedAt)}</span>
                </>
              ) : (
                <span className="faint">nicht verknüpft</span>
              )}
            </dd>
          </>
        )}
        {punishments !== null && (
          <>
            <dt>Strafen</dt>
            <dd>
              {punishments === 0 ? <span className="faint">keine</span> : (
                <>
                  {active.length > 0 ? `${active.length} aktiv, ` : ""}
                  {punishments} insgesamt{" "}
                  <button className="linklike small" onClick={() => onTab("punish")}>ansehen</button>
                </>
              )}
            </dd>
          </>
        )}
        <dt>UUID</dt>
        <dd>
          <button className="linklike mono small" onClick={copy} title="Kopieren">
            {player.uuid}
          </button>
        </dd>
      </dl>

      {canMove && (
        <div className="player-actions">
          <Field label="Auf einen anderen Server schicken">
            <div className="row" style={{ flexWrap: "nowrap" }}>
              <select value={target} onChange={(e) => setTarget(e.target.value)}>
                <option value="">Server wählen …</option>
                {targets
                  .filter((t) => t.name !== player.server)
                  .map((t) => (
                    <option key={t.name} value={t.name}>
                      {t.name} ({t.onlinePlayers}/{t.maxPlayers})
                    </option>
                  ))}
              </select>
              <button className="btn" disabled={!target} onClick={move}>
                Verschieben
              </button>
            </div>
          </Field>
          <Field label="Aus dem Netzwerk werfen">
            <div className="row" style={{ flexWrap: "nowrap" }}>
              <input
                placeholder="Grund, z. B. Bitte Regeln lesen"
                value={reason}
                maxLength={200}
                onChange={(e) => setReason(e.target.value)}
                onKeyDown={(e) => e.key === "Enter" && kick()}
              />
              <button className="btn danger" onClick={kick}>
                Kicken
              </button>
            </div>
          </Field>
        </div>
      )}
    </div>
  );
}

function RanksTab({
  member,
  overview,
  canManage,
  onSave,
}: {
  member: RankMember | undefined;
  overview: RanksOverview;
  canManage: boolean;
  onSave: (groupNodes: RankNode[]) => void;
}) {
  const current = useMemo(() => new Map(playerGroups(member).map((n) => [n.key.slice(6), n])), [member]);
  const [choice, setChoice] = useState<Record<string, number | "keep" | null>>(() => {
    const initial: Record<string, number | "keep" | null> = {};
    overview.groups.forEach((g) => {
      const node = current.get(g.name);
      initial[g.name] = node ? (node.expiry ? "keep" : 0) : null;
    });
    return initial;
  });

  const save = () => {
    const now = Math.floor(Date.now() / 1000);
    const nodes: RankNode[] = [];
    for (const [name, value] of Object.entries(choice)) {
      if (value === null) continue;
      const expiry = value === "keep" ? current.get(name)?.expiry ?? null : value === 0 ? null : now + value * 86400;
      nodes.push({ key: `group.${name}`, value: true, contexts: {}, expiry });
    }
    onSave(nodes);
  };

  return (
    <fieldset disabled={!canManage} className="plain-fieldset">
      <div className="member-groups">
        {overview.groups.map((g) => {
          const value = choice[g.name];
          const existing = current.get(g.name);
          return (
            <div className="member-group" key={g.name}>
              <Check checked={value !== null} onChange={(on) => setChoice({ ...choice, [g.name]: on ? 0 : null })} label={g.name} />
              {value !== null ? (
                <select
                  value={value === "keep" ? "keep" : String(value)}
                  onChange={(e) => setChoice({ ...choice, [g.name]: e.target.value === "keep" ? "keep" : Number(e.target.value) })}
                >
                  {existing?.expiry && <option value="keep">bis {dateTime(existing.expiry * 1000)}</option>}
                  {DURATIONS.map((d) => (
                    <option key={d.days} value={d.days}>
                      {d.label}
                    </option>
                  ))}
                </select>
              ) : (
                <span />
              )}
            </div>
          );
        })}
      </div>
      <p className="muted small">Gilt auf allen Servern und Proxies – sofort, wenn der Spieler online ist, sonst beim nächsten Join.</p>
      {canManage && (
        <div className="row">
          <span className="spacer" />
          <button className="btn primary" onClick={save}>
            Ränge speichern
          </button>
        </div>
      )}
    </fieldset>
  );
}

interface Row {
  key: string;
  value: boolean;
  scope: string;
  /** "keep" = unchanged expiry, number = days from now (0 = permanent). */
  duration: number | "keep";
  expiry?: number | null;
  /** A context the editor cannot show; kept as it is. */
  contexts?: Record<string, string>;
}

function toRow(node: RankNode): Row {
  const keys = Object.keys(node.contexts ?? {});
  const simple = keys.length === 0 || (keys.length === 1 && keys[0] === TASK);
  return {
    key: node.key,
    value: node.value,
    scope: simple ? node.contexts?.[TASK] ?? "" : "",
    duration: node.expiry ? "keep" : 0,
    expiry: node.expiry ?? null,
    contexts: simple ? undefined : node.contexts,
  };
}

function PermissionsTab({
  own,
  tasks,
  canManage,
  onSave,
}: {
  own: RankNode[];
  tasks: { name: string; proxy: boolean }[];
  canManage: boolean;
  onSave: (nodes: RankNode[]) => void;
}) {
  const [rows, setRows] = useState<Row[]>(() => own.map(toRow));
  const [bulk, setBulk] = useState("");
  const [showBulk, setShowBulk] = useState(false);
  const known = useLoad(() => api.get<string[]>("/api/ranks/permissions"));
  const setRow = (i: number, patch: Partial<Row>) => setRows(rows.map((r, j) => (j === i ? { ...r, ...patch } : r)));
  const ownKey = JSON.stringify(own);

  useEffect(() => setRows(JSON.parse(ownKey).map(toRow)), [ownKey]);

  const save = () => {
    const now = Math.floor(Date.now() / 1000);
    onSave(
      rows
        .filter((r) => r.key.trim())
        .map((r) => ({
          key: r.key.trim(),
          value: r.value,
          contexts: r.contexts ?? (r.scope ? { [TASK]: r.scope } : {}),
          expiry: r.duration === "keep" ? r.expiry ?? null : r.duration === 0 ? null : now + r.duration * 86400,
        })),
    );
  };

  const addBulk = () => {
    const added: Row[] = [];
    for (const line of bulk.split(/\r?\n/)) {
      const text = line.trim();
      if (!text) continue;
      const negated = text.startsWith("-");
      const key = negated ? text.slice(1).trim() : text;
      if (key && !rows.some((r) => r.key === key && !r.scope)) added.push({ key, value: !negated, scope: "", duration: 0 });
    }
    setRows([...rows, ...added]);
    setBulk("");
    setShowBulk(false);
  };

  return (
    <fieldset disabled={!canManage} className="plain-fieldset">
      <p className="muted small" style={{ marginTop: 0 }}>
        Rechte nur für diesen Spieler, zusätzlich zu seinen Rängen. „Verboten“ schlägt dabei ein Recht aus einem Rang.
      </p>
      {rows.length === 0 ? (
        <p className="faint">Noch keine eigenen Rechte.</p>
      ) : (
        <div className="table-wrap">
          <table className="table perm-table">
            <thead>
              <tr>
                <th>Berechtigung</th>
                <th style={{ width: 130 }}>Wert</th>
                <th style={{ width: 150 }}>Gilt auf</th>
                <th style={{ width: 130 }}>Dauer</th>
                <th style={{ width: 40 }} />
              </tr>
            </thead>
            <tbody>
              {rows.map((row, i) => (
                <tr key={i}>
                  <td>
                    <input
                      className="mono"
                      list="player-known-permissions"
                      value={row.key}
                      placeholder="z. B. essentials.fly"
                      onChange={(e) => setRow(i, { key: e.target.value })}
                    />
                  </td>
                  <td>
                    <select value={row.value ? "1" : "0"} onChange={(e) => setRow(i, { value: e.target.value === "1" })}>
                      <option value="1">Erlaubt</option>
                      <option value="0">Verboten</option>
                    </select>
                  </td>
                  <td>
                    {row.contexts ? (
                      <span className="small muted">
                        {Object.entries(row.contexts)
                          .map(([k, v]) => `${k}=${v}`)
                          .join(", ")}
                      </span>
                    ) : (
                      <select
                        value={tasks.find((t) => t.name.toLowerCase() === row.scope.toLowerCase())?.name ?? row.scope}
                        onChange={(e) => setRow(i, { scope: e.target.value })}
                      >
                        <option value="">Überall</option>
                        {tasks.map((t) => (
                          <option key={t.name} value={t.name}>
                            Nur {t.name}
                          </option>
                        ))}
                      </select>
                    )}
                  </td>
                  <td>
                    <select
                      value={row.duration === "keep" ? "keep" : String(row.duration)}
                      onChange={(e) => setRow(i, { duration: e.target.value === "keep" ? "keep" : Number(e.target.value) })}
                    >
                      {row.expiry ? <option value="keep">bis {dateTime(row.expiry * 1000)}</option> : null}
                      {DURATIONS.map((d) => (
                        <option key={d.days} value={d.days}>
                          {d.label}
                        </option>
                      ))}
                    </select>
                  </td>
                  <td>
                    <button className="btn ghost small icon" aria-label="Entfernen" onClick={() => setRows(rows.filter((_, j) => j !== i))}>
                      ✕
                    </button>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      <datalist id="player-known-permissions">
        {(known.data ?? []).map((p) => (
          <option key={p} value={p} />
        ))}
      </datalist>
      {showBulk && (
        <Field label="Eine Berechtigung pro Zeile" hint="Ein - davor verbietet sie">
          <textarea className="mono" rows={5} value={bulk} onChange={(e) => setBulk(e.target.value)} placeholder={"essentials.fly\n-essentials.god"} />
        </Field>
      )}
      {canManage && (
        <div className="row" style={{ marginTop: 10 }}>
          <button className="btn small" onClick={() => setRows([...rows, { key: "", value: true, scope: "", duration: 0 }])}>
            Recht hinzufügen
          </button>
          {showBulk ? (
            <button className="btn small" onClick={addBulk}>
              Einfügen
            </button>
          ) : (
            <button className="btn small ghost" onClick={() => setShowBulk(true)}>
              Mehrere einfügen
            </button>
          )}
          <span className="spacer" />
          <button className="btn primary" onClick={save}>
            Rechte speichern
          </button>
        </div>
      )}
    </fieldset>
  );
}

const PUNISH_DURATIONS = [
  { label: "1 Stunde", seconds: 3600 },
  { label: "1 Tag", seconds: 86400 },
  { label: "7 Tage", seconds: 7 * 86400 },
  { label: "30 Tage", seconds: 30 * 86400 },
  { label: "Dauerhaft", seconds: 0 },
];

const UNITS: Record<string, number> = { s: 1, m: 60, min: 60, h: 3600, std: 3600, d: 86400, t: 86400, w: 604800, mo: 2592000, y: 31536000, j: 31536000 };

/** "30m", "2h", "1d 12h", "2w", "3mo" – a bare number means minutes. Same rules as the server. */
function parseDuration(text: string): number | string {
  const t = text.trim().toLowerCase().replace(/,/g, " ");
  if (!t) return "Gib eine Dauer ein, z. B. 2h oder 1d 12h";
  const re = /(\d+)\s*(mo|min|m|std|h|d|t|w|j|y|s)?/y;
  let total = 0;
  let pos = 0;
  while (pos < t.length) {
    while (t[pos] === " ") pos++;
    if (pos >= t.length) break;
    re.lastIndex = pos;
    const m = re.exec(t);
    if (!m) return "Nicht verstanden – z. B. 30m, 2h, 1d 12h, 2w, 3mo";
    total += Number(m[1]) * UNITS[m[2] ?? "m"];
    pos = re.lastIndex;
  }
  if (total < 60) return "Mindestens eine Minute";
  if (total > 10 * 31536000) return "Höchstens 10 Jahre";
  return total;
}

/** "1 Tag 12 Stunden" */
function describeDuration(seconds: number): string {
  if (seconds <= 0) return "dauerhaft";
  const steps: [number, string, string][] = [
    [31536000, "Jahr", "Jahre"],
    [604800, "Woche", "Wochen"],
    [86400, "Tag", "Tage"],
    [3600, "Stunde", "Stunden"],
    [60, "Minute", "Minuten"],
  ];
  const parts: string[] = [];
  let rest = seconds;
  for (const [size, one, many] of steps) {
    if (parts.length === 2) break;
    const n = Math.floor(rest / size);
    if (n > 0) {
      parts.push(`${n} ${n === 1 ? one : many}`);
      rest -= n * size;
    } else if (parts.length > 0) break;
  }
  return parts.join(" ") || "1 Minute";
}

/** Ban or mute a player network-wide, see and lift what is in force, and the full history. */
function PunishTab({
  player,
  history,
  canPunish,
  onChanged,
}: {
  player: PlayerRef;
  history: Punishment[];
  canPunish: boolean;
  onChanged: () => void;
}) {
  const { toast, fail, confirm } = useFeedback();
  const [kind, setKind] = useState<"ban" | "mute">("mute");
  const [preset, setPreset] = useState<number | "custom">(86400);
  const [custom, setCustom] = useState("");
  const [reason, setReason] = useState("");
  const parsed = preset === "custom" ? parseDuration(custom) : preset;
  const duration = typeof parsed === "number" ? parsed : null;

  const create = async () => {
    if (!reason.trim()) {
      fail(new Error("Gib einen Grund an – der Spieler sieht ihn"));
      return;
    }
    if (duration === null) {
      fail(new Error(String(parsed)));
      return;
    }
    if (kind === "ban") {
      const ok = await confirm({
        title: `${player.name} bannen?`,
        text: `${player.name} kann das Netzwerk ${duration ? "für " + describeDuration(duration) : "dauerhaft"} nicht betreten${
          player.server ? " und fliegt sofort raus" : ""
        }.`,
        confirm: "Bannen",
        danger: true,
      });
      if (!ok) return;
    }
    try {
      await api.post("/api/punishments", { kind, uuid: player.uuid, name: player.name, reason: reason.trim(), duration });
      toast(`${player.name} ${kind === "ban" ? "gebannt" : "gemutet"}`);
      setReason("");
      onChanged();
    } catch (e) {
      fail(e);
    }
  };

  const revoke = async (p: Punishment) => {
    try {
      await api.post(`/api/punishments/${p.id}/revoke`);
      toast(p.kind === "ban" ? `${player.name} entbannt` : `${player.name} entmutet`);
      onChanged();
    } catch (e) {
      fail(e);
    }
  };

  return (
    <div>
      {canPunish && (
        <div className="punish-form">
          <div className="row" style={{ flexWrap: "nowrap" }}>
            <select value={kind} onChange={(e) => setKind(e.target.value as "ban" | "mute")} style={{ width: 130 }}>
              <option value="mute">Muten</option>
              <option value="ban">Bannen</option>
            </select>
            <select
              value={preset}
              onChange={(e) => setPreset(e.target.value === "custom" ? "custom" : Number(e.target.value))}
              style={{ width: 150 }}
            >
              {PUNISH_DURATIONS.map((d) => (
                <option key={d.seconds} value={d.seconds}>
                  {d.label}
                </option>
              ))}
              <option value="custom">Eigene Dauer …</option>
            </select>
            {preset === "custom" && (
              <input
                placeholder="z. B. 2h, 1d 12h"
                value={custom}
                autoFocus
                onChange={(e) => setCustom(e.target.value)}
                style={{ width: 130 }}
                aria-invalid={custom.trim() !== "" && duration === null}
              />
            )}
            <input
              placeholder="Grund – sieht der Spieler"
              value={reason}
              maxLength={200}
              onChange={(e) => setReason(e.target.value)}
              onKeyDown={(e) => e.key === "Enter" && create()}
            />
            <button className={kind === "ban" ? "btn danger" : "btn"} onClick={create}>
              {kind === "ban" ? "Bannen" : "Muten"}
            </button>
          </div>
          {preset === "custom" && custom.trim() !== "" && (
            <p className={duration === null ? "small error-text" : "small"}>
              {duration === null
                ? String(parsed)
                : `${kind === "ban" ? "Bann" : "Mute"} für ${describeDuration(duration)} – bis ${new Date(Date.now() + duration * 1000).toLocaleString("de-DE", { dateStyle: "short", timeStyle: "short" })}`}
            </p>
          )}
          <p className="muted small">
            {kind === "ban"
              ? "Gilt im ganzen Netzwerk. Ist der Spieler online, fliegt er sofort raus."
              : "Der Spieler kann nicht mehr chatten und keine Privatnachrichten (/msg, /r …) schreiben."}{" "}
            Eine bestehende Strafe derselben Art wird ersetzt.
          </p>
        </div>
      )}
      {history.length === 0 ? (
        <p className="faint">Keine Strafen bisher.</p>
      ) : (
        <div className="table-wrap">
          <table className="table">
            <thead>
              <tr>
                <th>Art</th>
                <th>Grund</th>
                <th>Dauer</th>
                <th>Von</th>
                <th />
              </tr>
            </thead>
            <tbody>
              {history.map((p) => {
                const live = isActive(p);
                return (
                  <tr key={p.id} style={live ? undefined : { opacity: 0.55 }}>
                    <td>
                      {p.kind === "ban" ? "Ban" : "Mute"}
                      <div className="faint small">{dateTime(p.createdAt)}</div>
                    </td>
                    <td>{p.reason}</td>
                    <td className="small">
                      {live ? untilText(p) : p.revokedAt ? `aufgehoben von ${p.revokedBy}` : "abgelaufen"}
                    </td>
                    <td className="muted small">{p.createdBy}</td>
                    <td className="actions">
                      {live && canPunish && (
                        <button className="btn ghost small" onClick={() => revoke(p)}>
                          Aufheben
                        </button>
                      )}
                    </td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        </div>
      )}
    </div>
  );
}
