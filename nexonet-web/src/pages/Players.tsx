import { useEffect, useMemo, useState } from "react";
import { Link, useNavigate, useParams } from "react-router-dom";
import { api, enc, type Punishment, type RanksOverview, type Service } from "../api";
import { useCan } from "../auth";
import { useLive } from "../live";
import { relTime } from "../format";
import { Empty, PageHeader, Tabs, useFeedback, useLoad } from "../ui";
import PlayerDialog, {
  OwnPermissionsTag,
  PunishmentTags,
  ownPermissions,
  playerGroups,
  untilText,
  type PlayerProfile,
  type PlayerRef,
} from "../components/PlayerDialog";

interface KnownPlayer {
  uuid: string;
  name: string;
  lastSeen: number;
  lastServer?: string | null;
  online: boolean;
}

type Tab = "online" | "all" | "punish";

export default function Players() {
  const services = useLive<Service[]>("services", []);
  const { can } = useCan();
  const { toast, fail } = useFeedback();
  const [tab, setTab] = useState<Tab>("online");
  const [filter, setFilter] = useState("");
  const [message, setMessage] = useState("");
  const [selected, select] = useState<PlayerRef | null>(null);
  // the open player is part of the address, so a profile can be linked: /players/<uuid>
  const { uuid } = useParams();
  const navigate = useNavigate();
  const setSelected = (player: PlayerRef | null) => {
    select(player);
    navigate(player ? `/players/${player.uuid}` : "/players", { replace: !!player && !!uuid });
  };
  useEffect(() => {
    if (!uuid) {
      select(null);
      return;
    }
    if (selected?.uuid === uuid) return;
    api.get<PlayerProfile>(`/api/players/${enc(uuid)}/profile`)
      .then((p) => select({ uuid, name: p.name ?? uuid, lastSeen: p.lastSeen, lastServer: p.lastServer }))
      .catch(() => select({ uuid, name: uuid }));
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [uuid]);
  const ranks = useLoad(() => (can("ranks.view") ? api.get<RanksOverview>("/api/ranks") : Promise.resolve(null)));
  const punishments = useLoad(() => api.get<Punishment[]>("/api/punishments").catch(() => [] as Punishment[]));
  const activeOf = (uuid: string) => (punishments.data ?? []).filter((p) => p.uuid === uuid);
  const reloadAll = () => {
    ranks.reload();
    punishments.reload();
  };

  const proxies = services.filter((s) => s.environment === "VELOCITY" || s.environment === "BUNGEECORD");
  const targets = services.filter((s) => !proxies.includes(s) && s.state === "RUNNING");
  const online = useMemo(
    () =>
      proxies
        .flatMap((p) => p.players.map((player) => ({ ...player, proxy: p.name, task: p.task })))
        .sort((a, b) => a.name.localeCompare(b.name)),
    [proxies],
  );
  const visibleOnline = online.filter((p) => !filter || p.name.toLowerCase().includes(filter.toLowerCase()));
  const memberOf = (uuid: string) => ranks.data?.users.find((u) => u.uuid === uuid);

  // The dialog follows a player who switches servers, and shows them as offline when they leave.
  const current: PlayerRef | null = selected
    ? (() => {
        const live = online.find((p) => p.uuid === selected.uuid);
        return live ? { ...selected, ...live } : { ...selected, server: null, proxy: null };
      })()
    : null;

  const broadcast = async () => {
    if (!message.trim()) return;
    try {
      const result = await api.post<{ proxies: number }>("/api/network/broadcast", { message });
      toast(`Nachricht an ${result.proxies} Proxy${result.proxies === 1 ? "" : "s"} gesendet`);
      setMessage("");
    } catch (e) {
      fail(e);
    }
  };

  return (
    <>
      <PageHeader title="Spieler" sub={`${online.length} Spieler im ganzen Netzwerk online.`} />
      {can("services.command") && (
        <div className="row" style={{ marginBottom: 18 }}>
          <input
            placeholder="Nachricht an alle Spieler, z. B. Neustart in 5 Minuten"
            value={message}
            maxLength={256}
            onChange={(e) => setMessage(e.target.value)}
            onKeyDown={(e) => e.key === "Enter" && broadcast()}
            style={{ maxWidth: 520 }}
          />
          <button className="btn" onClick={broadcast}>
            An alle senden
          </button>
        </div>
      )}

      <Tabs<Tab>
        value={tab}
        onChange={setTab}
        tabs={[
          { id: "online", label: `Online (${online.length})` },
          { id: "all", label: "Alle Spieler" },
          { id: "punish", label: punishments.data?.length ? `Gebannt & gemutet (${punishments.data.length})` : "Gebannt & gemutet" },
        ]}
      />

      {tab === "online" && (
        <>
          <div className="row" style={{ marginBottom: 12 }}>
            <input placeholder="Spieler suchen" value={filter} onChange={(e) => setFilter(e.target.value)} style={{ maxWidth: 280 }} />
          </div>
          <div className="table-wrap">
            <table className="table" data-mh="2 4">
              <thead>
                <tr>
                  <th>Spieler</th>
                  <th>Ränge</th>
                  <th>Server</th>
                  <th>Proxy</th>
                </tr>
              </thead>
              <tbody>
                {visibleOnline.map((player) => (
                  <tr key={player.uuid} className="clickable" onClick={() => setSelected(player)}>
                    <td>
                      <span className="name">{player.name}</span> <OwnPermissionsTag member={memberOf(player.uuid)} />{" "}
                      <PunishmentTags active={activeOf(player.uuid)} />
                    </td>
                    <td>
                      <RankTags uuid={player.uuid} ranks={ranks.data} />
                    </td>
                    <td>
                      {player.server ? (
                        <Link to={`/services/${enc(player.server)}`} onClick={(e) => e.stopPropagation()}>
                          {player.server}
                        </Link>
                      ) : (
                        "–"
                      )}
                    </td>
                    <td className="muted">{player.proxy}</td>
                  </tr>
                ))}
              </tbody>
            </table>
            {visibleOnline.length === 0 && <Empty title={filter ? "Kein Spieler gefunden" : "Gerade ist niemand online"} />}
          </div>
        </>
      )}

      {tab === "all" && <AllPlayers ranks={ranks.data} punishments={punishments.data ?? []} onOpen={setSelected} />}
      {tab === "punish" && (
        <ActivePunishments list={punishments.data ?? []} onOpen={setSelected} onChanged={punishments.reload} />
      )}

      {current && <PlayerDialog player={current} targets={targets} onClose={() => setSelected(null)} onChanged={reloadAll} />}
    </>
  );
}

function RankTags({ uuid, ranks }: { uuid: string; ranks: RanksOverview | null | undefined }) {
  if (!ranks) return <span className="faint">–</span>;
  const groups = playerGroups(ranks.users.find((u) => u.uuid === uuid));
  if (!groups.length) return <span className="faint">default</span>;
  return (
    <span className="tags">
      {groups.map((n) => (
        <span className="tag" key={n.key}>
          {n.key.slice(6)}
        </span>
      ))}
    </span>
  );
}

/** Everyone who was online once, plus players with a rank – searchable, also offline. */
function AllPlayers({
  ranks,
  punishments,
  onOpen,
}: {
  ranks: RanksOverview | null | undefined;
  punishments: Punishment[];
  onOpen: (player: PlayerRef) => void;
}) {
  const { fail } = useFeedback();
  const [query, setQuery] = useState("");
  const [onlyOwn, setOnlyOwn] = useState(false);
  const [known, setKnown] = useState<KnownPlayer[] | null>(null);
  const [looking, setLooking] = useState(false);

  useEffect(() => {
    const timer = window.setTimeout(() => {
      api
        .get<KnownPlayer[]>(`/api/players/known?q=${enc(query.trim())}&limit=300`)
        .then(setKnown)
        .catch(() => setKnown([]));
    }, 200);
    return () => window.clearTimeout(timer);
  }, [query]);

  // Players with a rank in NexoNet that the network has not seen yet are listed too.
  const list = useMemo(() => {
    const result: KnownPlayer[] = [...(known ?? [])];
    const lower = query.trim().toLowerCase();
    for (const user of ranks?.users ?? []) {
      if (result.some((r) => r.uuid === user.uuid)) continue;
      const name = user.name ?? user.uuid;
      if (lower && !name.toLowerCase().includes(lower)) continue;
      result.push({ uuid: user.uuid, name, lastSeen: 0, online: false });
    }
    const member = (uuid: string) => ranks?.users.find((u) => u.uuid === uuid);
    return onlyOwn ? result.filter((r) => ownPermissions(member(r.uuid)).length > 0) : result;
  }, [known, ranks, query, onlyOwn]);

  const lookup = async () => {
    setLooking(true);
    try {
      const player = await api.get<{ uuid: string; name: string }>(`/api/ranks/lookup?name=${enc(query.trim())}`);
      onOpen({ uuid: player.uuid, name: player.name });
    } catch (e) {
      fail(e);
    } finally {
      setLooking(false);
    }
  };

  const validName = /^[A-Za-z0-9_]{3,16}$/.test(query.trim());

  return (
    <>
      <div className="row" style={{ marginBottom: 12 }}>
        <input placeholder="Name suchen – auch offline" value={query} onChange={(e) => setQuery(e.target.value)} style={{ maxWidth: 280 }} />
        <label className="row small" style={{ gap: 6 }}>
          <input type="checkbox" checked={onlyOwn} onChange={(e) => setOnlyOwn(e.target.checked)} />
          Nur mit eigenen Rechten
        </label>
      </div>
      <div className="table-wrap">
        <table className="table" data-mh="2">
          <thead>
            <tr>
              <th>Spieler</th>
              <th>Ränge</th>
              <th>Zuletzt</th>
            </tr>
          </thead>
          <tbody>
            {list.map((player) => (
              <tr
                key={player.uuid}
                className="clickable"
                onClick={() => onOpen({ uuid: player.uuid, name: player.name, lastSeen: player.lastSeen || null, lastServer: player.lastServer })}
              >
                <td>
                  <span className={`player-dot${player.online ? " on" : ""}`} aria-hidden="true" />
                  <span className="name">{player.name}</span>{" "}
                  <OwnPermissionsTag member={ranks?.users.find((u) => u.uuid === player.uuid)} />{" "}
                  <PunishmentTags active={punishments.filter((p) => p.uuid === player.uuid)} />
                </td>
                <td>
                  <RankTags uuid={player.uuid} ranks={ranks} />
                </td>
                <td className="muted">
                  {player.online
                    ? "jetzt online"
                    : player.lastSeen
                      ? `${relTime(player.lastSeen)}${player.lastServer ? ` · ${player.lastServer}` : ""}`
                      : "noch nie gesehen"}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
        {known && list.length === 0 && (
          <Empty title={query ? `Niemand namens „${query}“ war bisher im Netzwerk` : "Noch keine Spieler gesehen"}>
            {validName && (
              <button className="btn" disabled={looking} onClick={lookup}>
                {query.trim()} bei Mojang suchen
              </button>
            )}
          </Empty>
        )}
      </div>
      {known && list.length > 0 && validName && !list.some((p) => p.name.toLowerCase() === query.trim().toLowerCase()) && (
        <p className="muted small" style={{ marginTop: 8 }}>
          Nicht dabei?{" "}
          <button className="linklike" disabled={looking} onClick={lookup}>
            {query.trim()} bei Mojang suchen
          </button>
        </p>
      )}
    </>
  );
}

/** Everything in force right now – ban or mute, with a quick way to lift it. */
function ActivePunishments({
  list,
  onOpen,
  onChanged,
}: {
  list: Punishment[];
  onOpen: (player: PlayerRef) => void;
  onChanged: () => void;
}) {
  const { can } = useCan();
  const { toast, fail } = useFeedback();
  const revoke = async (p: Punishment) => {
    try {
      await api.post(`/api/punishments/${p.id}/revoke`);
      toast(p.kind === "ban" ? `${p.name} entbannt` : `${p.name} entmutet`);
      onChanged();
    } catch (e) {
      fail(e);
    }
  };
  if (list.length === 0) {
    return <Empty title="Niemand ist gebannt oder gemutet">Strafen vergibst du im Fenster eines Spielers unter „Strafen“.</Empty>;
  }
  return (
    <div className="table-wrap">
      <table className="table" data-mh="5">
        <thead>
          <tr>
            <th>Spieler</th>
            <th>Art</th>
            <th>Grund</th>
            <th>Dauer</th>
            <th>Von</th>
            <th />
          </tr>
        </thead>
        <tbody>
          {list.map((p) => (
            <tr key={p.id} className="clickable" onClick={() => onOpen({ uuid: p.uuid, name: p.name })}>
              <td className="name">{p.name}</td>
              <td>
                <span className="tag tag-punish">{p.kind === "ban" ? "Ban" : "Mute"}</span>
              </td>
              <td>{p.reason}</td>
              <td className="small">{untilText(p)}</td>
              <td className="muted small">
                {p.createdBy} · {relTime(p.createdAt)}
              </td>
              <td className="actions">
                {can("players.punish") && (
                  <button
                    className="btn ghost small"
                    onClick={(e) => {
                      e.stopPropagation();
                      revoke(p);
                    }}
                  >
                    Aufheben
                  </button>
                )}
              </td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}
