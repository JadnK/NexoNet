import { useEffect, useRef, useState } from "react";
import { api, enc, type CachedSoftware, type JavaRuntime, type VersionInfo } from "../api";
import { useCan } from "../auth";
import { useLiveEvents } from "../live";
import { bytes, dateTime } from "../format";
import { Empty, Field, Lamp, PageHeader, Tabs, useFeedback, useLoad } from "../ui";
import UploadProgress, { type Progress } from "../components/UploadProgress";

type Tab = "download" | "cache" | "custom" | "java";

interface SoftwareType {
  id: string;
  name: string;
  description: string;
  proxy: boolean;
}

export default function Software() {
  const { can } = useCan();
  const [tab, setTab] = useState<Tab>("download");
  return (
    <>
      <PageHeader
        title="Software & Java"
        sub="Server-Jars werden beim ersten Start automatisch geladen. Hier kannst du sie vorab laden, aufräumen und Java verwalten."
      />
      <Tabs<Tab>
        value={tab}
        onChange={setTab}
        tabs={[
          { id: "download", label: "Herunterladen", hidden: !can("software.manage") },
          { id: "cache", label: "Vorhanden" },
          { id: "custom", label: "Eigene Jars" },
          { id: "java", label: "Java" },
        ]}
      />
      {tab === "download" && <Download />}
      {tab === "cache" && <Cache />}
      {tab === "custom" && <Custom />}
      {tab === "java" && <Java />}
    </>
  );
}

function Download() {
  const types = useLoad(() => api.get<SoftwareType[]>("/api/software/types"));
  const [type, setType] = useState("PAPER");
  const [versions, setVersions] = useState<VersionInfo[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const { toast, fail } = useFeedback();

  useEffect(() => {
    setVersions(null);
    setError(null);
    api.get<VersionInfo[]>(`/api/software/${type}/versions`).then(setVersions).catch((e) => setError(e.message));
  }, [type]);

  const download = async (version: string) => {
    try {
      await api.post("/api/software/download", { type, version, build: "latest" });
      toast(`Download gestartet: ${type.toLowerCase()} ${version}`);
    } catch (e) {
      fail(e);
    }
  };

  const available = (types.data ?? []).filter((t) => t.id !== "CUSTOM");
  const selected = available.find((t) => t.id === type);

  return (
    <div className="split">
      <div>
        <div className="table-wrap">
          <table className="table">
            <tbody>
              {available.map((t) => (
                <tr key={t.id} className="clickable" onClick={() => setType(t.id)} style={t.id === type ? { background: "var(--raise)" } : undefined}>
                  <td>
                    <div className="name">
                      {t.name} {t.proxy && <span className="tag">Proxy</span>}
                    </div>
                    <div className="muted small">{t.description}</div>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </div>
      <div>
        <div className="section-head">
          <h2>{selected?.name} – Versionen</h2>
        </div>
        {error && <p className="muted">{error}</p>}
        {!versions && !error && <p className="muted">Lade Versionen …</p>}
        {versions && (
          <div className="table-wrap" style={{ maxHeight: "60vh", overflowY: "auto" }}>
            <table className="table">
              <tbody>
                {versions.slice(0, 80).map((v) => (
                  <tr key={v.id}>
                    <td className="name">{v.id}</td>
                    <td className="muted small">
                      {v.stable ? "" : "Vorabversion · "}
                      {v.javaMin ? `Java ${v.javaMin}+` : ""}
                    </td>
                    <td className="actions">
                      <button className="btn small" onClick={() => download(v.id)}>
                        {type === "SPIGOT" ? "Bauen" : "Laden"}
                      </button>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </div>
    </div>
  );
}

function Cache() {
  const { data, reload } = useLoad(() => api.get<CachedSoftware[]>("/api/software/cache"));
  const { can } = useCan();
  const { toast, fail, confirm } = useFeedback();
  useLiveEvents("jobs", () => reload());

  const remove = async (c: CachedSoftware) => {
    if (!(await confirm({ title: "Jar löschen?", text: `${c.fileName} wird gelöscht. Sie wird beim nächsten Start bei Bedarf neu geladen.`, confirm: "Löschen", danger: true }))) return;
    try {
      await api.del(`/api/software/cache?type=${c.type}&version=${enc(c.version)}&build=${enc(c.build)}`);
      toast("Gelöscht");
      reload();
    } catch (e) {
      fail(e);
    }
  };

  return (
    <div className="table-wrap">
      <table className="table">
        <thead>
          <tr>
            <th>Software</th>
            <th>Version</th>
            <th>Build</th>
            <th className="right">Größe</th>
            <th>SHA-256</th>
            <th>Geladen</th>
            <th />
          </tr>
        </thead>
        <tbody>
          {(data ?? []).map((c) => (
            <tr key={`${c.type}-${c.version}-${c.build}`}>
              <td className="name">{c.type.toLowerCase()}</td>
              <td>{c.version}</td>
              <td>{c.build}</td>
              <td className="right">{bytes(c.size)}</td>
              <td className="mono small faint">{c.sha256.slice(0, 16)}…</td>
              <td className="muted">{dateTime(c.downloadedAt)}</td>
              <td className="actions">
                {can("software.manage") && (
                  <button className="btn ghost small" onClick={() => remove(c)}>
                    Löschen
                  </button>
                )}
              </td>
            </tr>
          ))}
        </tbody>
      </table>
      {data?.length === 0 && <Empty title="Noch nichts heruntergeladen" />}
    </div>
  );
}

function Custom() {
  const { data, reload } = useLoad(() => api.get<string[]>("/api/software/custom"));
  const { can } = useCan();
  const { toast, fail } = useFeedback();
  const ref = useRef<HTMLInputElement>(null);
  const [progress, setProgress] = useState<Progress | null>(null);

  return (
    <>
      <p className="muted">
        Für Server-Software, die NexoNet nicht selbst lädt. Wähle im Task die Art „Eigene Jar“.
      </p>
      {can("software.manage") && (
        <div className="row" style={{ marginBottom: 12 }}>
          <button className="btn" onClick={() => ref.current?.click()}>
            Jar hochladen
          </button>
          <input
            ref={ref}
            type="file"
            accept=".jar"
            hidden
            onChange={async (e) => {
              const file = e.target.files?.[0];
              if (!file) return;
              const label = `${file.name} wird hochgeladen`;
              setProgress({ label, loaded: 0, total: file.size });
              try {
                await api.upload("/api/software/custom", [file], "file", undefined, (loaded, sent) =>
                  setProgress({ label, loaded: sent > 0 ? (loaded / sent) * file.size : 0, total: file.size, finishing: sent > 0 && loaded >= sent }),
                );
                toast(`${file.name} hochgeladen`);
                reload();
              } catch (err) {
                fail(err);
              } finally {
                setProgress(null);
                e.target.value = "";
              }
            }}
          />
        </div>
      )}
      <UploadProgress progress={progress} />
      <div className="table-wrap">
        <table className="table">
          <tbody>
            {(data ?? []).map((name) => (
              <tr key={name}>
                <td className="name">{name}</td>
                <td className="actions">
                  {can("software.manage") && (
                    <button
                      className="btn ghost small"
                      onClick={async () => {
                        try {
                          await api.del(`/api/software/custom/${enc(name)}`);
                          reload();
                        } catch (err) {
                          fail(err);
                        }
                      }}
                    >
                      Löschen
                    </button>
                  )}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
        {data?.length === 0 && <Empty title="Keine eigenen Jars" />}
      </div>
    </>
  );
}

function Java() {
  const { data, reload, setData } = useLoad(() => api.get<JavaRuntime[]>("/api/java"));
  const { can } = useCan();
  const { toast, fail } = useFeedback();
  const [feature, setFeature] = useState(25);
  const [path, setPath] = useState("");
  useLiveEvents("jobs", () => reload());

  return (
    <div className="split">
      <div className="table-wrap">
        <table className="table">
          <thead>
            <tr>
              <th>Java</th>
              <th>Pfad</th>
              <th />
            </tr>
          </thead>
          <tbody>
            {(data ?? []).map((j) => (
              <tr key={j.id}>
                <td className="nowrap">
                  <span className="state">
                    <Lamp color="green" />
                    <strong>Java {j.feature}</strong>
                  </span>
                  <div className="muted small">
                    {j.version} · {j.vendor}
                  </div>
                </td>
                <td className="mono small">{j.path}</td>
                <td className="actions">
                  {can("software.manage") && (
                    <button
                      className="btn ghost small"
                      onClick={async () => {
                        try {
                          await api.del(`/api/java/${j.id}`);
                          reload();
                        } catch (e) {
                          fail(e);
                        }
                      }}
                    >
                      {j.managed ? "Löschen" : "Entfernen"}
                    </button>
                  )}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      {can("software.manage") && (
        <div className="panel">
          <div className="panel-body" style={{ display: "flex", flexDirection: "column", gap: 14 }}>
            <h2>Java hinzufügen</h2>
            <p className="muted small">
              Minecraft 26.x braucht Java 25, 1.20.5 bis 1.21.x Java 21. Fehlt beim Start eine Version, lädt NexoNet sie
              selbst – hier kannst du das vorab erledigen.
            </p>
            <div className="row">
              <select value={feature} onChange={(e) => setFeature(Number(e.target.value))} style={{ maxWidth: 160 }}>
                {[25, 21, 17, 11, 8].map((v) => (
                  <option key={v} value={v}>
                    Java {v}
                  </option>
                ))}
              </select>
              <button
                className="btn primary"
                onClick={async () => {
                  try {
                    await api.post("/api/java/download", { feature });
                    toast(`Java ${feature} wird geladen`);
                  } catch (e) {
                    fail(e);
                  }
                }}
              >
                Eclipse Temurin laden
              </button>
            </div>
            <Field label="Oder vorhandene Installation eintragen" hint="Pfad zum Java-Ordner oder zur java-Datei">
              <div className="row">
                <input value={path} onChange={(e) => setPath(e.target.value)} placeholder="/usr/lib/jvm/java-21" style={{ flex: 1 }} />
                <button
                  className="btn"
                  onClick={async () => {
                    try {
                      await api.post("/api/java/path", { path });
                      setPath("");
                      reload();
                    } catch (e) {
                      fail(e);
                    }
                  }}
                >
                  Hinzufügen
                </button>
              </div>
            </Field>
            <button
              className="btn ghost"
              onClick={async () => {
                try {
                  setData(await api.post<JavaRuntime[]>("/api/java/detect"));
                  toast("Neu gesucht");
                } catch (e) {
                  fail(e);
                }
              }}
            >
              Erneut nach Java suchen
            </button>
          </div>
        </div>
      )}
    </div>
  );
}
