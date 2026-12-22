import { useEffect, useState } from "react";
import { api, enc, type AuditEntry } from "../api";
import { dateTime } from "../format";
import { Empty, PageHeader } from "../ui";

export default function Audit() {
  const [entries, setEntries] = useState<AuditEntry[]>([]);
  const [user, setUser] = useState("");
  const [action, setAction] = useState("");
  const [done, setDone] = useState(false);

  const load = async (before?: number) => {
    const list = await api.get<AuditEntry[]>(
      `/api/audit?limit=100&user=${enc(user)}&action=${enc(action)}${before ? `&before=${before}` : ""}`,
    );
    setEntries((current) => (before ? [...current, ...list] : list));
    setDone(list.length < 100);
  };

  useEffect(() => {
    const timer = setTimeout(() => load(), 250);
    return () => clearTimeout(timer);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [user, action]);

  return (
    <>
      <PageHeader title="Protokoll" sub="Jede Aktion im Panel, jeder Login-Versuch und jeder Konsolenbefehl – mit Benutzer, Zeit und IP." />
      <div className="row" style={{ marginBottom: 12 }}>
        <input placeholder="Benutzer" value={user} onChange={(e) => setUser(e.target.value)} style={{ maxWidth: 200 }} />
        <input placeholder="Aktion, z. B. service.command" value={action} onChange={(e) => setAction(e.target.value)} style={{ maxWidth: 260 }} />
      </div>
      <div className="table-wrap">
        <table className="table" data-mh="2 6">
          <thead>
            <tr>
              <th>Zeit</th>
              <th>Benutzer</th>
              <th>Aktion</th>
              <th>Ziel</th>
              <th>Details</th>
              <th>IP</th>
            </tr>
          </thead>
          <tbody>
            {entries.map((entry) => (
              <tr key={entry.id}>
                <td className="nowrap muted">{dateTime(entry.ts)}</td>
                <td className="nowrap">{entry.username}</td>
                <td className="mono small nowrap" style={entry.action.includes("failed") ? { color: "#f0a597" } : undefined}>
                  {entry.action}
                </td>
                <td>{entry.target}</td>
                <td className="small" style={{ maxWidth: 420, overflowWrap: "anywhere" }}>
                  {entry.details}
                </td>
                <td className="mono small faint">{entry.ip}</td>
              </tr>
            ))}
          </tbody>
        </table>
        {entries.length === 0 && <Empty title="Keine Einträge" />}
      </div>
      {!done && entries.length > 0 && (
        <button className="btn" style={{ marginTop: 12 }} onClick={() => load(entries[entries.length - 1].id)}>
          Ältere laden
        </button>
      )}
    </>
  );
}
