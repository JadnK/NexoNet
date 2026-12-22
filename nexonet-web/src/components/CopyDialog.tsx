import { useEffect, useMemo, useState } from "react";
import { api, enc, type FileEntry, type Service, type TemplateInfo } from "../api";
import { useCan } from "../auth";
import { Check, Field, Modal, Tabs, useFeedback } from "../ui";

export interface CopySource {
  kind: "service" | "template";
  name: string;
  /** Task of a service – used to suggest its template as the target. */
  task?: string;
}

interface Props {
  source: CopySource;
  /** Paths of the selected entries, relative to the source root. */
  paths: string[];
  /** Folder the selection lives in; suggested as the target folder. */
  folder: string;
  onClose: () => void;
  onDone: () => void;
}

type Kind = "template" | "service";

interface CopyResult {
  ok: boolean;
  copied?: number;
  skipped?: number;
  job?: string;
  files?: number;
}

function parent(path: string) {
  const i = path.lastIndexOf("/");
  return i < 0 ? "" : path.slice(0, i);
}

/** Copies the selected files and folders into a template or another server. */
export default function CopyDialog({ source, paths, folder, onClose, onDone }: Props) {
  const { can } = useCan();
  const { toast, fail } = useFeedback();
  const [kind, setKind] = useState<Kind>(source.kind === "service" ? "template" : "service");
  const [templates, setTemplates] = useState<TemplateInfo[] | null>(null);
  const [services, setServices] = useState<Service[] | null>(null);
  const [name, setName] = useState("");
  const [dir, setDir] = useState(folder);
  const [folders, setFolders] = useState<FileEntry[] | null>(null);
  const [overwrite, setOverwrite] = useState(false);
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    api.get<TemplateInfo[]>("/api/templates").then(setTemplates).catch(() => setTemplates([]));
    api.get<Service[]>("/api/services").then(setServices).catch(() => setServices([]));
  }, []);

  const options = useMemo(() => {
    if (kind === "template") {
      return (templates ?? [])
        .filter((t) => can("templates.edit", t.name))
        .map((t) => ({ value: t.name, label: t.name, note: t.usedBy.length ? `genutzt von ${t.usedBy.join(", ")}` : "" }));
    }
    const seen = new Set<string>();
    return (services ?? [])
      .filter((s) => can("services.files", s.task) && !seen.has(s.name) && !!seen.add(s.name))
      .sort((a, b) => Number(b.staticService) - Number(a.staticService) || a.name.localeCompare(b.name))
      .map((s) => ({
        value: s.name,
        label: s.name,
        note: s.staticService ? `statisch${s.state === "RUNNING" ? ", läuft" : ""}` : "dynamisch – nur bis zum Stopp",
      }));
  }, [kind, templates, services, can]);

  // Suggest a target: the template named like the service's task, otherwise the first other one.
  useEffect(() => {
    if (options.some((o) => o.value === name)) return;
    const own = (o: { value: string }) => !(kind === source.kind && o.value.toLowerCase() === source.name.toLowerCase());
    const task = source.task?.toLowerCase();
    const preferred = task ? options.find((o) => o.value.toLowerCase() === task && own(o)) : undefined;
    setName((preferred ?? options.find(own) ?? options[0])?.value ?? "");
  }, [options, kind, name, source]);

  const base = name ? `/api/${kind === "template" ? "templates" : "services"}/${enc(name)}` : null;

  useEffect(() => {
    if (!base) {
      setFolders(null);
      return;
    }
    let live = true;
    api
      .get<FileEntry[]>(`${base}/files?path=${enc(dir)}`)
      .then((list) => live && setFolders(list.filter((e) => e.directory)))
      .catch(() => live && setFolders([]));
    return () => {
      live = false;
    };
  }, [base, dir]);

  const selected = options.find((o) => o.value === name);
  const dynamicTarget = kind === "service" && !!selected?.note.startsWith("dynamisch");
  const sameTarget = kind === source.kind && name.toLowerCase() === source.name.toLowerCase();
  const what = paths.length === 1 ? paths[0].split("/").pop() : `${paths.length} Einträge`;

  const submit = async () => {
    if (!name) return;
    setBusy(true);
    try {
      const result = await api.post<CopyResult>("/api/files/copy", {
        source: { kind: source.kind, name: source.name },
        target: { kind, name },
        paths,
        dir,
        overwrite,
      });
      if (result.job) {
        toast(`${result.files} Dateien werden im Hintergrund kopiert – Fortschritt oben bei den Aufgaben`);
      } else {
        const skipped = result.skipped ? `, ${result.skipped} vorhandene übersprungen` : "";
        toast(`${what} nach ${name}${dir ? "/" + dir : ""} kopiert (${result.copied} Dateien${skipped})`);
      }
      onDone();
      onClose();
    } catch (e) {
      fail(e);
    } finally {
      setBusy(false);
    }
  };

  const crumbs = dir ? dir.split("/").filter(Boolean) : [];

  return (
    <Modal
      title={`${what} kopieren`}
      onClose={onClose}
      footer={
        <>
          <button className="btn ghost" onClick={onClose}>
            Abbrechen
          </button>
          <button className="btn primary" onClick={submit} disabled={!name || busy}>
            {busy ? "Kopiere …" : "Kopieren"}
          </button>
        </>
      }
    >
      <div className="copy-dialog">
        <Tabs
          value={kind}
          onChange={(k) => {
            setKind(k);
            setName("");
          }}
          tabs={[
            { id: "template", label: "In Template" },
            { id: "service", label: "In Server" },
          ]}
        />
        <Field
          label={kind === "template" ? "Template" : "Server"}
          hint={dynamicTarget ? "Dieser Server ist dynamisch: kopierte Dateien sind nach dem Stoppen weg." : selected?.note || undefined}
        >
          <select value={name} onChange={(e) => setName(e.target.value)} disabled={!options.length}>
            {!options.length && <option value="">{templates && services ? "Kein Ziel mit Schreibrecht" : "Lade …"}</option>}
            {options.map((o) => (
              <option key={o.value} value={o.value}>
                {o.label}
                {kind === "service" && o.note ? ` (${o.note})` : ""}
              </option>
            ))}
          </select>
        </Field>

        <Field label="Zielordner" hint="Leer = oberste Ebene. Fehlende Ordner werden angelegt.">
          <input value={dir} placeholder="/" onChange={(e) => setDir(e.target.value.replace(/^\/+/, ""))} spellCheck={false} />
        </Field>
        {base && (
          <div className="folder-pick">
            <div className="path">
              <button onClick={() => setDir("")}>{name}</button>
              {crumbs.map((part, i) => (
                <span key={i}>
                  <span className="sep">/</span>
                  <button onClick={() => setDir(crumbs.slice(0, i + 1).join("/"))}>{part}</button>
                </span>
              ))}
            </div>
            <ul>
              {dir && (
                <li>
                  <button onClick={() => setDir(parent(dir))}>↰ Eine Ebene höher</button>
                </li>
              )}
              {folders?.map((f) => (
                <li key={f.path}>
                  <button onClick={() => setDir(f.path)}>▸ {f.name}</button>
                </li>
              ))}
              {folders && folders.length === 0 && (
                <li className="muted">Keine Unterordner</li>
              )}
            </ul>
          </div>
        )}

        <Check
          checked={overwrite}
          onChange={setOverwrite}
          label="Vorhandene Dateien überschreiben"
          hint="Aus: Dateien, die am Ziel schon existieren, bleiben unverändert."
        />
        {sameTarget && <p className="muted small">Kopie innerhalb von {name}: wähle einen anderen Zielordner.</p>}
        <p className="muted small">
          {paths.length === 1 ? <code>{paths[0]}</code> : `${paths.length} Einträge`} → <code>{name || "…"}/{dir}</code>.
          Große Mengen laufen im Hintergrund weiter.
        </p>
      </div>
    </Modal>
  );
}
