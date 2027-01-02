import { Link } from "react-router-dom";
import { useEffect, useState } from "react";
import { api } from "../api";
import { Check, CopyField, Field, Lamp, Loading, Notice, PageHeader, useFeedback, useLoad } from "../ui";

type Kind = "mariadb" | "postgresql";

interface DatabaseStatus {
  mode: "OFF" | "MANAGED" | "EXTERNAL";
  busy: string | null;
  error: string | null;
  docker: boolean;
  dockerInfo: string;
  container: string | null;
  containerState: string | null;
  dataFolder: string;
  kind?: Kind;
  host?: string;
  port?: number;
  database?: string;
  user?: string;
  password?: string;
  url?: string;
  version?: string;
  testError?: string;
  databases?: string[];
  adminUser?: string;
  tasks: { name: string; proxy: boolean; access: boolean }[];
}

const PLACEHOLDERS: [string, string][] = [
  ["%nexonet_db_type%", "mariadb oder postgresql – passt direkt für LuckPerms storage-method"],
  ["%nexonet_db_host%", "Host"],
  ["%nexonet_db_port%", "Port"],
  ["%nexonet_db_address%", "Host:Port in einem"],
  ["%nexonet_db_name%", "Datenbank (nexonet)"],
  ["%nexonet_db_user%", "Benutzer"],
  ["%nexonet_db_password%", "Passwort"],
  ["%nexonet_db_url%", "JDBC-URL"],
];

const LUCKPERMS = `storage-method: '%nexonet_db_type%'
data:
  address: '%nexonet_db_address%'
  database: '%nexonet_db_name%'
  username: '%nexonet_db_user%'
  password: '%nexonet_db_password%'`;

const JAVA = `Database db = NexoNetApi.get().database().orElseThrow();
try (Connection c = db.connect()) {
    // …
}
// oder für einen Pool (HikariCP): db.url(), db.user(), db.password()`;

const kindName = (k?: Kind) => (k === "postgresql" ? "PostgreSQL" : "MariaDB");

export default function DatabasePage() {
  const status = useLoad(() => api.get<DatabaseStatus>("/api/database"));
  const { toast, fail } = useFeedback();
  const [kind, setKind] = useState<Kind>("mariadb");
  const [how, setHow] = useState<"managed" | "external">("managed");
  const [form, setForm] = useState({ host: "", port: "3306", database: "", user: "", password: "" });
  const [password, setPassword] = useState<string | null>(null);
  const [newName, setNewName] = useState("");
  const [working, setWorking] = useState(false);
  const [admin, setAdmin] = useState({ user: "", password: "" });

  const data = status.data;
  const busy = data?.busy;

  // while the database is being created, ask again every two seconds
  useEffect(() => {
    if (!busy) return;
    const timer = window.setInterval(() => status.reload(), 2000);
    return () => window.clearInterval(timer);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [busy]);

  if (!data) return status.error ? <Notice kind="error">{status.error}</Notice> : <Loading />;

  const run = async (action: () => Promise<unknown>, done?: string) => {
    setWorking(true);
    try {
      const result = await action();
      if (result && typeof result === "object" && "mode" in result) {
        status.setData(result as DatabaseStatus);
      } else {
        status.reload();
      }
      if (done) toast(done);
      return true;
    } catch (e) {
      fail(e);
      return false;
    } finally {
      setWorking(false);
    }
  };

  const create = () => run(() => api.post<DatabaseStatus>("/api/database/managed", { kind }));
  const connect = () =>
    run(() => api.post<DatabaseStatus>("/api/database/external", { kind, ...form, port: Number(form.port) }), "Datenbank verbunden");
  const showPassword = async () => {
    try {
      const full = await api.get<DatabaseStatus>("/api/database?secrets=true");
      setPassword(full.password ?? "");
    } catch (e) {
      fail(e);
    }
  };
  const setAccess = (task: string, access: boolean) =>
    run(() => api.put<DatabaseStatus>("/api/database/access", { tasks: { [task]: access } }));

  return (
    <>
      <PageHeader title="Datenbank" sub="Eine gemeinsame SQL-Datenbank für Plugins auf allen Servern – LuckPerms, Economy, Statistiken." />

      {busy && <Notice>{busy}</Notice>}
      {!busy && data.error && <Notice kind="error">{data.error}</Notice>}

      {data.mode === "OFF" ? (
        <div className="form-block">
          <div className="explain">
            <h2>Einrichten</h2>
            <p>
              <strong>MariaDB</strong> ist die beste Wahl: Sie spricht MySQL, und MySQL unterstützen fast alle Plugins. PostgreSQL
              können deutlich weniger.
            </p>
            <p>
              NexoNet kann die Datenbank selbst in Docker betreiben – mit eigenen Passwörtern, nur lokal erreichbar, Daten im
              NexoNet-Ordner. Oder du verbindest eine, die es schon gibt.
            </p>
          </div>
          <div className="fields">
            <Field label="Datenbank">
              <select
                value={kind}
                onChange={(e) => {
                  const k = e.target.value as Kind;
                  setKind(k);
                  setForm((f) => ({ ...f, port: k === "postgresql" ? "5432" : "3306" }));
                }}
              >
                <option value="mariadb">MariaDB (MySQL-kompatibel, empfohlen)</option>
                <option value="postgresql">PostgreSQL</option>
              </select>
            </Field>
            <div className="row">
              <label className="check">
                <input type="radio" checked={how === "managed"} onChange={() => setHow("managed")} />
                <span>Von NexoNet erstellen</span>
              </label>
              <label className="check">
                <input type="radio" checked={how === "external"} onChange={() => setHow("external")} />
                <span>Eigene verbinden</span>
              </label>
            </div>

            {how === "managed" ? (
              <>
                <p className="muted small">
                  <Lamp color={data.docker ? "green" : "red"} />{" "}
                  {data.docker ? `Docker ${data.dockerInfo} ist bereit.` : `Docker: ${data.dockerInfo}`}
                </p>
                <div>
                  <button className="btn primary" disabled={!data.docker || !!busy || working} onClick={create}>
                    {kindName(kind)} erstellen
                  </button>
                </div>
              </>
            ) : (
              <>
                <div className="grid-2">
                  <Field label="Host">
                    <input value={form.host} placeholder="db.example.de" onChange={(e) => setForm({ ...form, host: e.target.value })} />
                  </Field>
                  <Field label="Port">
                    <input type="number" value={form.port} onChange={(e) => setForm({ ...form, port: e.target.value })} />
                  </Field>
                  <Field label="Datenbank">
                    <input value={form.database} onChange={(e) => setForm({ ...form, database: e.target.value })} />
                  </Field>
                  <Field label="Benutzer">
                    <input value={form.user} autoComplete="off" onChange={(e) => setForm({ ...form, user: e.target.value })} />
                  </Field>
                </div>
                <Field label="Passwort">
                  <input
                    type="password"
                    autoComplete="new-password"
                    value={form.password}
                    onChange={(e) => setForm({ ...form, password: e.target.value })}
                  />
                </Field>
                <div>
                  <button
                    className="btn primary"
                    disabled={working || !form.host.trim() || !form.database.trim() || !form.user.trim()}
                    onClick={connect}
                  >
                    Testen und verbinden
                  </button>
                </div>
              </>
            )}
          </div>
        </div>
      ) : (
        <>
          <div className="form-block">
            <div className="explain">
              <h2>Verbindung</h2>
              <p>
                {data.mode === "MANAGED"
                  ? `NexoNet betreibt diese Datenbank im Docker-Container ${data.container}. Die Daten liegen in ${data.dataFolder}.`
                  : "Eine eigene Datenbank, die NexoNet nur weitergibt."}
              </p>
              <p>So erreichen Server die Datenbank. Diese Seite sehen nur Benutzer mit dem Recht „Netzwerk-Datenbank“.</p>
            </div>
            <div className="fields">
              <p>
                <Lamp color={data.version ? "green" : "red"} />{" "}
                {data.version ? (
                  <>
                    {kindName(data.kind)} läuft <span className="muted">({data.version})</span>
                  </>
                ) : (
                  <>Nicht erreichbar: {data.testError}</>
                )}
                {data.mode === "MANAGED" && data.containerState && <span className="muted"> · Container: {data.containerState}</span>}
              </p>
              {data.mode === "MANAGED" && !data.containerState && (
                <Notice kind="error">
                  <p style={{ margin: "0 0 8px" }}>
                    Der Container {data.container} fehlt – etwa nach dem Umzug auf einen neuen Server. NexoNet legt ihn neu an;
                    liegen Datenbanken aus einem Import bereit, werden sie gleich danach eingespielt. Danach die Server neu starten.
                  </p>
                  <button className="btn" disabled={!!data.busy} onClick={() => run(() => api.post<DatabaseStatus>("/api/database/managed", { kind: data.kind }), "Container wird angelegt")}>
                    Container neu anlegen
                  </button>
                </Notice>
              )}
              <div className="grid-2">
                <Field label="Host">
                  <CopyField value={data.host ?? ""} />
                </Field>
                <Field label="Port">
                  <CopyField value={String(data.port ?? "")} />
                </Field>
                <Field label="Datenbank">
                  <CopyField value={data.database ?? ""} />
                </Field>
                <Field label="Benutzer">
                  <CopyField value={data.user ?? ""} />
                </Field>
              </div>
              <Field label="Passwort">
                {password === null ? (
                  <div>
                    <button className="btn" onClick={showPassword}>
                      Passwort anzeigen
                    </button>
                  </div>
                ) : (
                  <CopyField value={password} />
                )}
              </Field>
              <Field label="JDBC-URL">
                <CopyField value={data.url ?? ""} />
              </Field>
              <div className="row">
                <button className="btn" disabled={working} onClick={() => run(() => api.post("/api/database/test"), "Verbindung steht")}>
                  Verbindung testen
                </button>
                {data.mode === "MANAGED" &&
                  (data.containerState === "running" ? (
                    <button className="btn" disabled={working} onClick={() => run(() => api.post<DatabaseStatus>("/api/database/container/stop"))}>
                      Container stoppen
                    </button>
                  ) : (
                    <button className="btn" disabled={working} onClick={() => run(() => api.post<DatabaseStatus>("/api/database/container/start"))}>
                      Container starten
                    </button>
                  ))}
                <button
                  className="btn danger"
                  disabled={working}
                  onClick={() => {
                    const question =
                      data.mode === "MANAGED"
                        ? "Datenbank trennen? Der Container wird gestoppt, die Daten bleiben erhalten."
                        : "Datenbank trennen? Server bekommen danach keine Zugangsdaten mehr.";
                    if (window.confirm(question)) {
                      run(() => api.post<DatabaseStatus>("/api/database/disconnect"), "Getrennt");
                    }
                  }}
                >
                  Trennen
                </button>
              </div>
            </div>
          </div>

          <div className="form-block">
            <div className="explain">
              <h2>Zugang</h2>
              <p>
                Nur Server der angehakten Tasks bekommen die Zugangsdaten – als Platzhalter in ihren Config-Dateien, als
                Umgebungsvariablen <code>NEXONET_DB_…</code> und über die Java-API.
              </p>
              <p>Gilt ab dem nächsten Start eines Servers.</p>
            </div>
            <div className="fields">
              {data.tasks.length === 0 && <p className="muted">Noch keine Tasks.</p>}
              {data.tasks.map((t) => (
                <Check
                  key={t.name}
                  checked={t.access}
                  disabled={working}
                  onChange={(c) => setAccess(t.name, c)}
                  label={t.name}
                  hint={t.proxy ? "Proxy" : undefined}
                />
              ))}
            </div>
          </div>

          <div className="form-block">
            <div className="explain">
              <h2>Platzhalter</h2>
              <p>
                Schreib sie in eine Config im Template, z. B. die von LuckPerms. NexoNet setzt beim Start die echten Werte ein – in
                Dateien im Server-Ordner, in <code>config/</code> und in <code>plugins/</code>.
              </p>
              <p>Bei statischen Servern bleibt die ausgefüllte Datei danach so stehen.</p>
            </div>
            <div className="fields">
              <div className="table-wrap">
                <table className="table">
                  <tbody>
                    {PLACEHOLDERS.map(([key, what]) => (
                      <tr key={key}>
                        <td className="mono">{key}</td>
                        <td className="muted">{what}</td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
              <Field label="Beispiel: plugins/LuckPerms/config.yml">
                <pre className="snippet">{LUCKPERMS}</pre>
              </Field>
            </div>
          </div>

          <div className="form-block">
            <div className="explain">
              <h2>Java-API</h2>
              <p>
                In eigenen Plugins gibt <code>NexoNetApi.get().database()</code> Host, Port, Benutzer, Passwort und JDBC-URL. Für
                MariaDB ist der MySQL-Treiber schon in Paper enthalten.
              </p>
            </div>
            <div className="fields">
              <pre className="snippet">{JAVA}</pre>
            </div>
          </div>

          <div className="form-block">
            <div className="explain">
              <h2>Datenbanken</h2>
              <p>
                Klick auf eine Datenbank zeigt ihre Tabellen und Daten – dort lassen sich Zeilen bearbeiten, SQL ausführen und
                Tabellen als CSV laden. Plugins können sich <code>{data.database}</code> teilen – die meisten nutzen eigene Tabellennamen. Wer eine eigene
                möchte, legt sie hier an; der Benutzer {data.user} darf sie nutzen.
              </p>
            </div>
            <div className="fields">
              {data.databases && data.databases.length > 0 && (
                <div className="db-list">
                  {data.databases.map((name) => (
                    <Link key={name} to={`/database/${encodeURIComponent(name)}`} className="db-link">
                      <span className="mono">{name}</span>
                      {name === data.database && <span className="muted small">Netzwerk-Datenbank</span>}
                      <span className="open">Öffnen</span>
                    </Link>
                  ))}
                </div>
              )}
              <div className="row" style={{ flexWrap: "nowrap" }}>
                <input placeholder="z. B. luckperms" value={newName} onChange={(e) => setNewName(e.target.value.toLowerCase())} />
                <button
                  className="btn"
                  disabled={working || !/^[a-z][a-z0-9_]{0,47}$/.test(newName)}
                  onClick={async () => {
                    if (await run(() => api.post<DatabaseStatus>("/api/database/databases", { name: newName }), `${newName} angelegt`)) {
                      setNewName("");
                    }
                  }}
                >
                  Anlegen
                </button>
              </div>
              {data.mode === "EXTERNAL" && (
                <div className="admin-login">
                  <p className="muted small">
                    {data.adminUser
                      ? `Datenbanken anlegen und löschen läuft über den Admin-Zugang ${data.adminUser}; Plugins bekommen weiter ${data.user}.`
                      : `Darf ${data.user} keine Datenbanken anlegen, hier einen Admin-Zugang (z. B. root) eintragen. Plugins bekommen weiter ${data.user}.`}
                  </p>
                  <div className="row" style={{ flexWrap: "wrap" }}>
                    <input
                      placeholder={data.adminUser || "Admin-Benutzer"}
                      value={admin.user}
                      autoComplete="off"
                      onChange={(e) => setAdmin({ ...admin, user: e.target.value })}
                    />
                    <input
                      type="password"
                      placeholder="Passwort"
                      value={admin.password}
                      autoComplete="new-password"
                      onChange={(e) => setAdmin({ ...admin, password: e.target.value })}
                    />
                    <button
                      className="btn"
                      disabled={working || !admin.user || !admin.password}
                      onClick={async () => {
                        if (await run(() => api.put<DatabaseStatus>("/api/database/admin", admin), "Admin-Zugang gespeichert")) {
                          setAdmin({ user: "", password: "" });
                        }
                      }}
                    >
                      Speichern
                    </button>
                    {data.adminUser && (
                      <button
                        className="btn ghost"
                        disabled={working}
                        onClick={() => run(() => api.put<DatabaseStatus>("/api/database/admin", { user: "" }), "Admin-Zugang entfernt")}
                      >
                        Entfernen
                      </button>
                    )}
                  </div>
                </div>
              )}
            </div>
          </div>
        </>
      )}
    </>
  );
}
