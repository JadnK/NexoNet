import { useState } from "react";
import { Link, useNavigate, useParams } from "react-router-dom";
import { api, enc } from "../api";
import DataGrid from "../components/DataGrid";
import { bytes } from "../format";
import { Loading, Modal, Notice, PageHeader, Tabs, useFeedback, useLoad } from "../ui";

interface TableInfo {
  name: string;
  type: "table" | "view";
  rows?: number;
  bytes?: number;
}

interface QueryResult {
  columns: string[];
  rows: (string | null)[][];
  more: boolean;
  updated: number;
  millis: number;
}

/** One database: its tables, and an SQL console. */
export default function DatabaseBrowse() {
  const { db = "" } = useParams();
  const navigate = useNavigate();
  const { toast, fail } = useFeedback();
  const tables = useLoad(() => api.get<TableInfo[]>(`/api/database/db/${enc(db)}/tables`), [db]);
  const [tab, setTab] = useState<"tables" | "sql">("tables");
  const [filter, setFilter] = useState("");
  const [sql, setSql] = useState("");
  const [result, setResult] = useState<QueryResult | null>(null);
  const [queryError, setQueryError] = useState<string | null>(null);
  const [running, setRunning] = useState(false);
  const [dropping, setDropping] = useState(false);
  const [confirm, setConfirm] = useState("");

  const run = async () => {
    if (!sql.trim()) return;
    setRunning(true);
    setQueryError(null);
    try {
      const r = await api.post<QueryResult>(`/api/database/db/${enc(db)}/query`, { sql });
      setResult(r);
      if (r.updated >= 0) tables.reload();
    } catch (e) {
      setResult(null);
      setQueryError(e instanceof Error ? e.message : String(e));
    } finally {
      setRunning(false);
    }
  };

  const drop = async () => {
    try {
      await api.post(`/api/database/databases/${enc(db)}/drop`, { confirm });
      toast(`Datenbank ${db} gelöscht`);
      navigate("/database");
    } catch (e) {
      fail(e);
    }
  };

  const list = (tables.data ?? []).filter((t) => t.name.toLowerCase().includes(filter.toLowerCase()));

  return (
    <>
      <PageHeader
        crumb={<Link to="/database">Datenbank</Link>}
        title={db}
        sub={tables.data ? `${tables.data.length} Tabellen` : undefined}
        actions={
          <button className="btn ghost" onClick={() => setDropping(true)}>
            Datenbank löschen
          </button>
        }
      />
      <Tabs
        value={tab}
        onChange={setTab}
        tabs={[
          { id: "tables", label: "Tabellen" },
          { id: "sql", label: "SQL" },
        ]}
      />

      {tab === "tables" &&
        (tables.error ? (
          <Notice kind="error">{tables.error}</Notice>
        ) : !tables.data ? (
          <Loading />
        ) : (
          <>
            {tables.data.length > 8 && (
              <div className="row" style={{ marginBottom: 12 }}>
                <input placeholder="Tabelle suchen" value={filter} onChange={(e) => setFilter(e.target.value)} />
              </div>
            )}
            <div className="table-wrap">
              <table className="table">
                <thead>
                  <tr>
                    <th>Tabelle</th>
                    <th className="right">Zeilen</th>
                    <th className="right hide-mobile">Größe</th>
                  </tr>
                </thead>
                <tbody>
                  {list.length === 0 && (
                    <tr>
                      <td colSpan={3} className="muted">
                        {tables.data.length === 0 ? "Noch keine Tabellen – Plugins legen sie beim ersten Start an." : "Keine Treffer"}
                      </td>
                    </tr>
                  )}
                  {list.map((t) => (
                    <tr key={t.name} className="clickable" onClick={() => navigate(`/database/${enc(db)}/${enc(t.name)}`)}>
                      <td>
                        <span className="mono">{t.name}</span>
                        {t.type === "view" && (
                          <span className="tag" style={{ marginLeft: 8 }}>
                            Ansicht
                          </span>
                        )}
                      </td>
                      <td className="right muted nowrap">{t.rows == null ? "–" : `≈ ${t.rows.toLocaleString("de-DE")}`}</td>
                      <td className="right muted nowrap hide-mobile">{t.bytes == null ? "–" : bytes(t.bytes)}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
            <p className="muted small">Zeilenzahlen sind Schätzwerte der Datenbank; die genaue Zahl steht in der Tabelle.</p>
          </>
        ))}

      {tab === "sql" && (
        <div className="sql-console">
          <textarea
            className="mono"
            rows={6}
            spellCheck={false}
            placeholder={`SELECT * FROM ${tables.data?.[0]?.name ?? "tabelle"} LIMIT 20`}
            value={sql}
            onChange={(e) => setSql(e.target.value)}
            onKeyDown={(e) => {
              if (e.key === "Enter" && (e.ctrlKey || e.metaKey)) {
                e.preventDefault();
                run();
              }
            }}
          />
          <div className="row">
            <button className="btn primary" onClick={run} disabled={running || !sql.trim()}>
              {running ? "Läuft …" : "Ausführen"}
            </button>
            <span className="muted small hide-mobile">Strg + Enter · eine Anweisung · Änderungen gelten sofort</span>
          </div>
          {queryError && <Notice kind="error">{queryError}</Notice>}
          {result &&
            (result.updated >= 0 ? (
              <Notice>
                {result.updated} {result.updated === 1 ? "Zeile" : "Zeilen"} geändert · {result.millis} ms
              </Notice>
            ) : (
              <>
                <p className="muted small">
                  {result.rows.length}
                  {result.more ? "+" : ""} Zeilen · {result.millis} ms
                  {result.more && " · nur die ersten 1000 werden gezeigt"}
                </p>
                <DataGrid columns={result.columns.map((name) => ({ name }))} rows={result.rows} />
              </>
            ))}
        </div>
      )}

      {dropping && (
        <Modal
          title={`${db} löschen`}
          onClose={() => setDropping(false)}
          footer={
            <>
              <button className="btn ghost" onClick={() => setDropping(false)}>
                Abbrechen
              </button>
              <button className="btn danger" disabled={confirm !== db} onClick={drop}>
                Endgültig löschen
              </button>
            </>
          }
        >
          <p>Alle Tabellen und Daten von {db} sind danach weg. Plugins, die sie nutzen, verlieren ihre Daten.</p>
          <p className="muted small">Zum Bestätigen den Namen eingeben:</p>
          <input value={confirm} onChange={(e) => setConfirm(e.target.value)} placeholder={db} autoFocus />
        </Modal>
      )}
    </>
  );
}
