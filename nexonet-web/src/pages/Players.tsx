import { useMemo, useState } from "react";
import { Link } from "react-router-dom";
import { api, enc, type Service } from "../api";
import { useCan } from "../auth";
import { useLive } from "../live";
import { Empty, PageHeader, useFeedback } from "../ui";

export default function Players() {
  const services = useLive<Service[]>("services", []);
  const { can } = useCan();
  const { toast, fail } = useFeedback();
  const [filter, setFilter] = useState("");
  const [message, setMessage] = useState("");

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
              <tr key={player.uuid}>
                <td className="name">{player.name}</td>
                <td>{player.server ? <Link to={`/services/${enc(player.server)}`}>{player.server}</Link> : "–"}</td>
                <td className="muted">{player.proxy}</td>
                <td className="actions">
                  {can("services.players", player.task) && (
                    <>
                      <select
                        defaultValue=""
                        style={{ width: 170, display: "inline-block", minHeight: 28, padding: "2px 8px" }}
                        onChange={async (e) => {
                          const target = e.target.value;
                          e.target.value = "";
                          if (!target) return;
                          try {
                            await api.post(`/api/players/${player.uuid}/send`, { target });
                            toast(`${player.name} → ${target}`);
                          } catch (err) {
                            fail(err);
                          }
                        }}
                      >
                        <option value="">Verschieben nach …</option>
                        {targets.map((t) => (
                          <option key={t.name} value={t.name}>
                            {t.name}
                          </option>
                        ))}
                      </select>{" "}
                      <button
                        className="btn ghost small"
                        onClick={async () => {
                          try {
                            await api.post(`/api/players/${player.uuid}/kick`, { reason: "Vom Server geworfen" });
                            toast(`${player.name} gekickt`);
                          } catch (err) {
                            fail(err);
                          }
                        }}
                      >
                        Kicken
                      </button>
                    </>
                  )}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
        {players.length === 0 && <Empty title={filter ? "Kein Spieler gefunden" : "Gerade ist niemand online"} />}
      </div>
    </>
  );
}
