import { useEffect, useState } from "react";
import { useSearchParams } from "react-router-dom";
import { api, enc, type Project, type ProjectVersion, type Service, type TemplateInfo } from "../api";
import { useCan } from "../auth";
import { useLive } from "../live";
import { compact, dateTime } from "../format";
import { Empty, Field, Modal, PageHeader, Tabs, useFeedback } from "../ui";

const SOURCES = [
  { id: "modrinth", label: "Modrinth" },
  { id: "hangar", label: "Hangar (PaperMC)" },
  { id: "spigotmc", label: "SpigotMC" },
];

const PLATFORMS = [
  { id: "paper", label: "Paper / Spigot" },
  { id: "velocity", label: "Velocity" },
  { id: "bungeecord", label: "BungeeCord" },
  { id: "fabric", label: "Fabric (Mods)" },
];

export default function Marketplace() {
  const [params] = useSearchParams();
  const [source, setSource] = useState("modrinth");
  const [platform, setPlatform] = useState(params.get("platform") ?? "paper");
  const [query, setQuery] = useState("");
  const [submitted, setSubmitted] = useState("");
  const [page, setPage] = useState(0);
  const [results, setResults] = useState<{ projects: Project[]; total: number } | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [installing, setInstalling] = useState<Project | null>(null);

  useEffect(() => {
    setResults(null);
    setError(null);
    api
      .get<{ projects: Project[]; total: number }>(
        `/api/marketplace/search?source=${source}&platform=${platform}&page=${page}&q=${enc(submitted)}`,
      )
      .then(setResults)
      .catch((e) => setError(e.message));
  }, [source, platform, submitted, page]);

  const target = params.get("target") && params.get("name") ? { type: params.get("target")!, name: params.get("name")! } : null;

  return (
    <>
      <PageHeader
        title="Plugins finden"
        sub={
          target
            ? `Installiert direkt in ${target.type === "template" ? "das Template" : "den Service"} ${target.name}.`
            : "Durchsucht Modrinth, Hangar und SpigotMC und installiert Plugins direkt in ein Template oder einen laufenden Service."
        }
      />
      <Tabs value={source} onChange={(s) => { setSource(s); setPage(0); }} tabs={SOURCES} />
      <form
        className="row"
        style={{ marginBottom: 16 }}
        onSubmit={(e) => {
          e.preventDefault();
          setPage(0);
          setSubmitted(query);
        }}
      >
        <input placeholder="Suchen, z. B. LuckPerms" value={query} onChange={(e) => setQuery(e.target.value)} style={{ maxWidth: 360 }} />
        <select value={platform} onChange={(e) => { setPlatform(e.target.value); setPage(0); }} style={{ maxWidth: 200 }}>
          {PLATFORMS.map((p) => (
            <option key={p.id} value={p.id}>
              {p.label}
            </option>
          ))}
        </select>
        <button className="btn" type="submit">
          Suchen
        </button>
        {!submitted && <span className="muted small">Ohne Suchbegriff: die beliebtesten zuerst</span>}
      </form>
      {error && <p className="muted">{error}</p>}
      {!results && !error && <p className="muted">Suche …</p>}
      {results && results.projects.length === 0 && (
        <div className="panel">
          <Empty title="Nichts gefunden">Andere Quelle oder anderen Begriff versuchen.</Empty>
        </div>
      )}
      <div className="results">
        {results?.projects.map((project) => (
          <article className="result" key={`${project.source}-${project.id}`}>
            {project.iconUrl ? <img src={project.iconUrl} alt="" loading="lazy" /> : <div className="noicon" />}
            <div style={{ minWidth: 0 }}>
              <h3>{project.name}</h3>
              <div className="muted small">
                von {project.author} · {compact(project.downloads)} Downloads
                {project.updated ? ` · ${dateTime(project.updated).split(",")[0]}` : ""}
              </div>
              <div className="summary">{project.summary}</div>
              {project.note && <div className="small" style={{ color: "var(--yellow)", marginBottom: 6 }}>{project.note}</div>}
              <div className="row">
                <button className="btn small primary" disabled={!project.downloadable} onClick={() => setInstalling(project)}>
                  Installieren
                </button>
                <a className="btn small ghost" href={project.url} target="_blank" rel="noreferrer">
                  Seite öffnen
                </a>
              </div>
            </div>
          </article>
        ))}
      </div>
      {results && results.projects.length > 0 && (
        <div className="row" style={{ marginTop: 16 }}>
          <button className="btn" disabled={page === 0} onClick={() => setPage(page - 1)}>
            Zurück
          </button>
          <span className="muted">Seite {page + 1}</span>
          <button className="btn" disabled={results.projects.length < 20} onClick={() => setPage(page + 1)}>
            Weiter
          </button>
        </div>
      )}
      {installing && (
        <InstallDialog project={installing} platform={platform} preset={target} onClose={() => setInstalling(null)} />
      )}
    </>
  );
}

function InstallDialog({
  project,
  platform,
  preset,
  onClose,
}: {
  project: Project;
  platform: string;
  preset: { type: string; name: string } | null;
  onClose: () => void;
}) {
  const { can } = useCan();
  const { toast, fail } = useFeedback();
  const services = useLive<Service[]>("services", []);
  const [templates, setTemplates] = useState<TemplateInfo[]>([]);
  const [versions, setVersions] = useState<ProjectVersion[] | null>(null);
  const [versionId, setVersionId] = useState("");
  const [targetType, setTargetType] = useState(preset?.type ?? "template");
  const [targetName, setTargetName] = useState(preset?.name ?? "");
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    api.get<TemplateInfo[]>("/api/templates").then((list) => {
      setTemplates(list);
      if (!preset && list.length) setTargetName(list.find((t) => !t.name.startsWith("global-"))?.name ?? list[0].name);
    }).catch(() => undefined);
    api
      .get<ProjectVersion[]>(`/api/marketplace/${project.source}/${enc(project.id)}/versions?platform=${platform}`)
      .then((list) => {
        setVersions(list);
        if (list.length) setVersionId(list[0].id);
      })
      .catch((e) => setError(e.message));
  }, [project, platform, preset]);

  const templateTargets = templates.filter((t) => can("templates.plugins", t.name));
  const serviceTargets = services.filter((s) => can("services.plugins", s.task));

  const install = async () => {
    try {
      await api.post("/api/marketplace/install", {
        source: project.source,
        projectId: project.id,
        versionId,
        platform,
        targetType,
        targetName,
      });
      toast(`${project.name} wird installiert – Fortschritt oben unter Aufträge`);
      onClose();
    } catch (e) {
      fail(e);
    }
  };

  return (
    <Modal
      title={`${project.name} installieren`}
      onClose={onClose}
      footer={
        <>
          <button className="btn ghost" onClick={onClose}>
            Abbrechen
          </button>
          <button className="btn primary" onClick={install} disabled={!versions?.length || !targetName}>
            Installieren
          </button>
        </>
      }
    >
      {error && <p className="muted">{error}</p>}
      <Field label="Version">
        {versions === null && !error ? (
          <select disabled>
            <option>Lade …</option>
          </select>
        ) : versions && versions.length === 0 ? (
          <p className="muted">Keine passende Version für diese Plattform.</p>
        ) : (
          <select value={versionId} onChange={(e) => setVersionId(e.target.value)}>
            {versions?.map((v) => (
              <option key={v.id} value={v.id}>
                {v.version}
                {v.gameVersions.length ? ` · MC ${v.gameVersions.slice(-3).join(", ")}` : ""}
                {v.channel && v.channel.toLowerCase() !== "release" ? ` (${v.channel})` : ""}
              </option>
            ))}
          </select>
        )}
      </Field>
      <div className="grid-2">
        <Field label="Ziel">
          <select
            value={targetType}
            onChange={(e) => {
              setTargetType(e.target.value);
              setTargetName(e.target.value === "template" ? templateTargets[0]?.name ?? "" : serviceTargets[0]?.name ?? "");
            }}
          >
            <option value="template">Template (dauerhaft)</option>
            <option value="service">Laufender Service</option>
          </select>
        </Field>
        <Field label={targetType === "template" ? "Template" : "Service"}>
          <select value={targetName} onChange={(e) => setTargetName(e.target.value)}>
            {(targetType === "template" ? templateTargets.map((t) => t.name) : serviceTargets.map((s) => s.name)).map((n) => (
              <option key={n}>{n}</option>
            ))}
          </select>
        </Field>
      </div>
      <p className="muted small">
        {targetType === "template"
          ? "Das Plugin landet in plugins/ des Templates und ist ab dem nächsten Start in jedem Service des Tasks."
          : "Das Plugin wird sofort in plugins/ des Services gelegt. Es lädt nach einem Neustart – und verschwindet bei dynamischen Services beim Stoppen."}
      </p>
    </Modal>
  );
}
