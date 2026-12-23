import { useEffect, useState } from "react";
import { Link, useNavigate, useParams } from "react-router-dom";
import { api, enc } from "../api";
import DataGrid from "../components/DataGrid";
import { Loading, Modal, Notice, PageHeader, useFeedback, useLoad } from "../ui";

interface Column {
  name: string;
  type: string;
  nullable: boolean;
  key: boolean;
  autoIncrement: boolean;
  binary: boolean;
  default: string | null;
}

interface PageData {
  total: number;
  columns: Column[];
  rows: (string | null)[][];
  cut: boolean[][];
}

const PAGE = 50;

/** Rows of one table: page through, sort, search, edit, add, delete. */
export default function DatabaseTable() {
  const { db = "", table = "" } = useParams();
  const navigate = useNavigate();
  const { toast, fail } = useFeedback();
  const [offset, setOffset] = useState(0);
  const [sort, setSort] = useState<string | null>(null);
  const [desc, setDesc] = useState(false);
  const [search, setSearch] = useState("");
  const [query, setQuery] = useState("");
  const [editing, setEditing] = useState<number | "new" | null>(null);
  const [structure, setStructure] = useState(false);
  const [danger, setDanger] = useState<"truncate" | "drop" | null>(null);
  const [confirm, setConfirm] = useState("");

  // search once typing stops
  useEffect(() => {
    const timer = window.setTimeout(() => {
      setQuery(search);
      setOffset(0);
    }, 350);
    return () => window.clearTimeout(timer);
  }, [search]);

  const base = `/api/database/db/${enc(db)}`;
  const page = useLoad(
    () =>
      api.get<PageData>(
        `${base}/table?name=${enc(table)}&offset=${offset}&limit=${PAGE}` +
          (sort ? `&sort=${enc(sort)}&dir=${desc ? "desc" : "asc"}` : "") +
          (query ? `&q=${enc(query)}` : ""),
      ),
    [db, table, offset, sort, desc, query],
  );

  const data = page.data;
  const hasKey = !!data?.columns.some((c) => c.key);

  const toggleSort = (column: string) => {
    if (sort === column) {
      setDesc(!desc);
    } else {
      setSort(column);
      setDesc(false);
    }
    setOffset(0);
  };

  const tableAction = async () => {
    if (!danger) return;
    try {
      await api.post(`${base}/table-action`, { table, action: danger, confirm });
      toast(danger === "drop" ? `${table} gelöscht` : `${table} geleert`);
      setDanger(null);
      setConfirm("");
      if (danger === "drop") navigate(`/database/${enc(db)}`);
      else page.reload();
    } catch (e) {
      fail(e);
    }
  };

  return (
    <>
      <PageHeader
        crumb={
          <>
            <Link to="/database">Datenbank</Link> / <Link to={`/database/${enc(db)}`}>{db}</Link>
          </>
        }
        title={table}
        sub={data ? `${data.total.toLocaleString("de-DE")} Zeilen${query ? " gefunden" : ""}` : undefined}
        actions={
          <>
            <button className="btn primary" onClick={() => setEditing("new")} disabled={!data}>
              Neue Zeile
            </button>
            <a className="btn" href={`${base}/export?name=${enc(table)}`}>
              CSV
            </a>
            <button className="btn ghost" onClick={() => setStructure(!structure)}>
              {structure ? "Daten" : "Struktur"}
            </button>
          </>
        }
      />

      {page.error && <Notice kind="error">{page.error}</Notice>}
      {!data && !page.error && <Loading />}

      {data && structure && (
        <div className="table-wrap">
          <table className="table">
            <thead>
              <tr>
                <th>Spalte</th>
                <th>Typ</th>
                <th className="hide-mobile">Leer erlaubt</th>
                <th className="hide-mobile">Standard</th>
              </tr>
            </thead>
            <tbody>
              {data.columns.map((c) => (
                <tr key={c.name}>
                  <td className="mono">
                    {c.name}
                    {c.key && (
                      <span className="tag" style={{ marginLeft: 8 }}>
                        Schlüssel
                      </span>
                    )}
                    {c.autoIncrement && (
                      <span className="tag" style={{ marginLeft: 6 }}>
                        auto
                      </span>
                    )}
                  </td>
                  <td className="mono muted">{c.type}</td>
                  <td className="hide-mobile">{c.nullable ? "ja" : "nein"}</td>
                  <td className="mono muted hide-mobile">{c.default ?? "–"}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}

      {data && !structure && (
        <>
          <div className="row grid-tools">
            <input type="search" placeholder="In allen Spalten suchen" value={search} onChange={(e) => setSearch(e.target.value)} />
            <span className="spacer" />
            <button className="btn small" disabled={offset === 0} onClick={() => setOffset(Math.max(0, offset - PAGE))}>
              ← Zurück
            </button>
            <span className="muted small nowrap">
              {data.total === 0 ? "0" : `${offset + 1}–${Math.min(offset + PAGE, data.total)}`} von{" "}
              {data.total.toLocaleString("de-DE")}
            </span>
            <button className="btn small" disabled={offset + PAGE >= data.total} onClick={() => setOffset(offset + PAGE)}>
              Weiter →
            </button>
          </div>
          {!hasKey && <Notice>Diese Tabelle hat keinen Primärschlüssel. Zeilen lassen sich ansehen, ändern nur per SQL.</Notice>}
          <DataGrid
            columns={data.columns}
            rows={data.rows}
            cut={data.cut}
            sort={sort}
            descending={desc}
            onSort={toggleSort}
            onRow={(i) => setEditing(i)}
            empty={query ? "Keine Treffer" : "Die Tabelle ist leer"}
          />
          <div className="row" style={{ marginTop: 18 }}>
            <span className="spacer" />
            <button className="btn ghost" onClick={() => setDanger("truncate")}>
              Tabelle leeren
            </button>
            <button className="btn ghost" onClick={() => setDanger("drop")}>
              Tabelle löschen
            </button>
          </div>
        </>
      )}

      {data && editing !== null && (
        <RowEditor
          db={db}
          table={table}
          columns={data.columns}
          row={editing === "new" ? null : data.rows[editing]}
          cut={editing === "new" ? null : data.cut[editing]}
          editable={editing === "new" || hasKey}
          onClose={() => setEditing(null)}
          onSaved={(message) => {
            toast(message);
            setEditing(null);
            page.reload();
          }}
        />
      )}

      {danger && (
        <Modal
          title={danger === "drop" ? `${table} löschen` : `${table} leeren`}
          onClose={() => setDanger(null)}
          footer={
            <>
              <button className="btn ghost" onClick={() => setDanger(null)}>
                Abbrechen
              </button>
              <button className="btn danger" disabled={confirm !== table} onClick={tableAction}>
                {danger === "drop" ? "Endgültig löschen" : "Alle Zeilen löschen"}
              </button>
            </>
          }
        >
          <p>
            {danger === "drop" ? "Die Tabelle und alle Daten darin sind danach weg." : "Alle Zeilen werden gelöscht, die Tabelle bleibt."}{" "}
            Ein Plugin, das sie nutzt, verliert diese Daten.
          </p>
          <p className="muted small">Zum Bestätigen den Tabellennamen eingeben:</p>
          <input value={confirm} onChange={(e) => setConfirm(e.target.value)} placeholder={table} autoFocus />
        </Modal>
      )}
    </>
  );
}

function RowEditor({
  db,
  table,
  columns,
  row,
  cut,
  editable,
  onClose,
  onSaved,
}: {
  db: string;
  table: string;
  columns: Column[];
  row: (string | null)[] | null;
  cut: boolean[] | null;
  editable: boolean;
  onClose: () => void;
  onSaved: (message: string) => void;
}) {
  const { fail } = useFeedback();
  const isNew = row === null;
  const [values, setValues] = useState<(string | null)[]>(() =>
    columns.map((c, i) => (row === null ? (c.nullable && c.default === null && !c.autoIncrement ? null : "") : row[i])),
  );
  const [busy, setBusy] = useState(false);

  const readOnly = (i: number) => !editable || columns[i].binary || (!!cut?.[i] && !isNew);
  const key = () =>
    Object.fromEntries(columns.flatMap((c, i) => (c.key ? [[c.name, row?.[i] ?? null] as const] : [])));

  const save = async () => {
    const changed: Record<string, string | null> = {};
    columns.forEach((c, i) => {
      if (readOnly(i)) return;
      if (row === null) {
        // empty with a default or automatic value: the database fills it in
        if (values[i] === "" && (c.autoIncrement || c.default !== null)) return;
        changed[c.name] = values[i];
      } else if (values[i] !== row[i]) {
        changed[c.name] = values[i];
      }
    });
    if (!isNew && Object.keys(changed).length === 0) {
      onClose();
      return;
    }
    setBusy(true);
    try {
      await api.post(
        `/api/database/db/${enc(db)}/rows`,
        isNew ? { table, action: "insert", values: changed } : { table, action: "update", key: key(), values: changed },
      );
      onSaved(isNew ? "Zeile angelegt" : "Zeile gespeichert");
    } catch (e) {
      fail(e);
    } finally {
      setBusy(false);
    }
  };

  const remove = async () => {
    if (!window.confirm("Diese Zeile löschen?")) return;
    setBusy(true);
    try {
      await api.post(`/api/database/db/${enc(db)}/rows`, { table, action: "delete", key: key() });
      onSaved("Zeile gelöscht");
    } catch (e) {
      fail(e);
    } finally {
      setBusy(false);
    }
  };

  return (
    <Modal
      wide
      title={isNew ? "Neue Zeile" : editable ? "Zeile bearbeiten" : "Zeile"}
      onClose={onClose}
      footer={
        <>
          {!isNew && editable && (
            <button className="btn ghost" onClick={remove} disabled={busy}>
              Löschen
            </button>
          )}
          <span className="spacer" />
          <button className="btn ghost" onClick={onClose}>
            {editable ? "Abbrechen" : "Schließen"}
          </button>
          {editable && (
            <button className="btn primary" onClick={save} disabled={busy}>
              {isNew ? "Anlegen" : "Speichern"}
            </button>
          )}
        </>
      }
    >
      <div className="row-editor">
        {columns.map((c, i) => {
          const value = values[i];
          const long = (value?.length ?? 0) > 60 || /text|json/.test(c.type);
          const set = (v: string | null) => setValues((all) => all.map((x, j) => (j === i ? v : x)));
          return (
            <div key={c.name} className="cell-field">
              <label>
                <span className="mono">{c.name}</span>
                <span className="muted small">
                  {" "}
                  {c.type}
                  {c.key ? " · Schlüssel" : ""}
                  {c.autoIncrement ? " · automatisch" : ""}
                </span>
              </label>
              {readOnly(i) ? (
                <div className="readonly mono">
                  {value === null ? <span className="muted">NULL</span> : value}
                  {cut?.[i] && <span className="muted small"> (gekürzt – nur per SQL änderbar)</span>}
                </div>
              ) : value === null ? (
                <button className="btn small ghost" onClick={() => set("")}>
                  NULL – Wert eingeben
                </button>
              ) : long ? (
                <textarea className="mono" rows={4} value={value} onChange={(e) => set(e.target.value)} />
              ) : (
                <input
                  className="mono"
                  value={value}
                  placeholder={isNew && (c.autoIncrement || c.default !== null) ? `leer = ${c.autoIncrement ? "automatisch" : c.default}` : ""}
                  onChange={(e) => set(e.target.value)}
                />
              )}
              {!readOnly(i) && c.nullable && value !== null && (
                <button className="link-btn small" onClick={() => set(null)}>
                  auf NULL setzen
                </button>
              )}
            </div>
          );
        })}
      </div>
    </Modal>
  );
}
