import { useMemo, useState } from "react";
import { Link } from "react-router-dom";
import { api, enc, type RankMember, type RanksOverview, type Service } from "../api";
import { useCan } from "../auth";
import { useLive } from "../live";
import { dateTime } from "../format";
import { Empty, Field, Modal, PageHeader, useFeedback, useLoad } from "../ui";
import { MemberDialog, memberGroups } from "./Ranks";

export default function Players() {
  const services = useLive<Service[]>("services", []);
  const { can } = useCan();
  const { toast, fail } = useFeedback();
  const [filter, setFilter] = useState("");
  const [message, setMessage] = useState("");
  const [selected, setSelected] = useState<string | null>(null);

  const proxies = services.filter((s) => s.environment === "VELOCITY" || s.environment === "BUNGEECORD");
  const targets = services.filter((s) => !proxies.includes(s) && s.state === "RUNNING");
  const players = useMemo(
    () =>
      proxies
        .flatMap((p) => p.players.map((player) => ({ ...player, proxy: p.name, task: p.task })))
        .filter((p) => !filter || p.name.toLowerCase().includes(filter.toLowerCase()))
        .sort((a, b) => a.name.localeCompare(b.name)),
    [proxies, filter],
  );

  // Looked up live, so the dialog follows the player when they switch servers (and closes when they leave).
  const current = selected
    ? proxies.flatMap((p) => p.players.map((player) => ({ ...player, proxy: p.name, task: p.task }))).find((p) => p.uuid === selected)
    : undefined;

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
      <PageHeader title="Spieler" sub={`${players.length} Spieler im ganzen Netzwerk online.`} />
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
      <div className="row" style={{ marginBottom: 12 }}>
        <input placeholder="Spieler suchen" value={filter} onChange={(e) => setFilter(e.target.value)} style={{ maxWidth: 280 }} />
      </div>
      <div className="table-wrap">
        <table className="table">
          <thead>
            <tr>
              <th>Spieler</th>
              <th>Server</th>
              <th>Proxy</th>
              <th />
            </tr>
          </thead>
          <tbody>
            {players.map((player) => (
              <tr key={player.uuid} className="clickable" onClick={() => setSelected(player.uuid)}>
                <td className="name">{player.name}</td>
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
                <td className="actions">
                  <button className="btn ghost small">Verwalten</button>
                </td>
              </tr>
            ))}
          </tbody>
        </table>
        {players.length === 0 && <Empty title={filter ? "Kein Spieler gefunden" : "Gerade ist niemand online"} />}
      </div>
      {current && (
        <PlayerDialog
          player={current}
          targets={targets}
          canMove={can("services.players", current.task)}
          onClose={() => setSelected(null)}
        />
      )}
    </>
  );
}

interface OnlinePlayer {
  uuid: string;
  name: string;
  server?: string | null;
  proxy: string;
  task: string;
}

/** Everything about one online player: where they are, move, kick, ranks. */
function PlayerDialog({
  player,
  targets,
  canMove,
  onClose,
}: {
  player: OnlinePlayer;
  targets: Service[];
  canMove: boolean;
  onClose: () => void;
}) {
  const { can } = useCan();
  const { toast, fail } = useFeedback();
  const [target, setTarget] = useState("");
  const [reason, setReason] = useState("");
  const [editRanks, setEditRanks] = useState(false);
  const ranks = useLoad(() => (can("ranks.view") ? api.get<RanksOverview>("/api/ranks") : Promise.resolve(null)));
  const member: RankMember | undefined = ranks.data?.users.find((u) => u.uuid === player.uuid);
  const groups = member ? memberGroups(member) : [];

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
      onClose();
    } catch (e) {
      fail(e);
    }
  };

  return (
    <>
      <Modal title={player.name} onClose={onClose}>
        <dl className="facts">
          <dt>UUID</dt>
          <dd className="mono small">{player.uuid}</dd>
          <dt>Server</dt>
          <dd>{player.server ? <Link to={`/services/${enc(player.server)}`}>{player.server}</Link> : "wechselt gerade"}</dd>
          <dt>Proxy</dt>
          <dd>{player.proxy}</dd>
          {ranks.data && (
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
                </span>
                {can("ranks.manage") && (
                  <button className="btn ghost small" style={{ marginLeft: 8 }} onClick={() => setEditRanks(true)}>
                    Ränge bearbeiten
                  </button>
                )}
              </dd>
            </>
          )}
        </dl>

        {canMove && (
          <>
            <Field label="Verschieben">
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
            <Field label="Kicken">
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
          </>
        )}
      </Modal>
      {editRanks && ranks.data && (
        <MemberDialog
          member={member ?? { uuid: player.uuid, name: player.name, nodes: [], updatedAt: 0 }}
          groups={ranks.data.groups}
          onClose={() => setEditRanks(false)}
          onSaved={() => {
            setEditRanks(false);
            ranks.reload();
          }}
        />
      )}
    </>
  );
}
