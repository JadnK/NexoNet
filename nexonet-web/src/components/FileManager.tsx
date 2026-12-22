import { lazy, Suspense, useCallback, useEffect, useRef, useState, type DragEvent } from "react";
import UploadProgress, { type Progress } from "./UploadProgress";
import CopyDialog, { type CopySource } from "./CopyDialog";
import { api, enc, type FileEntry } from "../api";
import { bytes, dateTime } from "../format";
import { Empty, Modal, Field, useFeedback } from "../ui";

const CodeEditor = lazy(() => import("./CodeEditor"));

interface Props {
  /** API base, e.g. /api/services/Lobby-1 or /api/templates/Lobby */
  base: string;
  canWrite: boolean;
  canPlugins: boolean;
  archive?: boolean;
  label: string;
  /** Enables copying the selection into templates or other servers. */
  source?: CopySource;
}

function parent(path: string) {
  const i = path.lastIndexOf("/");
  return i < 0 ? "" : path.slice(0, i);
}

function isJar(name: string) {
  return /\.jar(\.disabled)?$/i.test(name);
}

interface UploadItem {
  file: File;
  /** Relative to the current folder, e.g. "LuckPerms/config.yml" for folder uploads. */
  path: string;
}

function fromFileList(files: FileList | File[]): UploadItem[] {
  return Array.from(files).map((file) => ({ file, path: file.webkitRelativePath || file.name }));
}

/** Reads a dropped file or folder (recursively) into upload items. */
async function walk(entry: FileSystemEntry, prefix: string): Promise<UploadItem[]> {
  if (entry.isFile) {
    const file = await new Promise<File>((resolve, reject) => (entry as FileSystemFileEntry).file(resolve, reject));
    return [{ file, path: prefix + entry.name }];
  }
  const reader = (entry as FileSystemDirectoryEntry).createReader();
  const children: FileSystemEntry[] = [];
  for (;;) {
    const batch = await new Promise<FileSystemEntry[]>((resolve, reject) => reader.readEntries(resolve, reject));
    if (!batch.length) break;
    children.push(...batch);
  }
  const nested = await Promise.all(children.map((child) => walk(child, `${prefix}${entry.name}/`)));
  return nested.flat();
}

/** Splits uploads into requests of at most 100 files and about 60 MB. */
function batches(items: UploadItem[]): UploadItem[][] {
  const result: UploadItem[][] = [];
  let current: UploadItem[] = [];
  let size = 0;
  for (const item of items) {
    if (current.length && (current.length >= 100 || size + item.file.size > 60 * 1024 * 1024)) {
      result.push(current);
      current = [];
      size = 0;
    }
    current.push(item);
    size += item.file.size;
  }
  if (current.length) result.push(current);
  return result;
}

/** Browse, edit, upload, rename and delete files of a template or service. */
export default function FileManager({ base, canWrite, canPlugins, archive, label, source }: Props) {
  const [path, setPath] = useState("");
  const [entries, setEntries] = useState<FileEntry[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [open, setOpen] = useState<{ path: string; content: string; original: string; binary: boolean } | null>(null);
  const [dragging, setDragging] = useState(false);
  const [prompt, setPrompt] = useState<{ kind: "mkdir" | "file" | "rename"; entry?: FileEntry } | null>(null);
  const [promptValue, setPromptValue] = useState("");
  const uploadRef = useRef<HTMLInputElement>(null);
  const folderRef = useRef<HTMLInputElement | null>(null);
  const importRef = useRef<HTMLInputElement>(null);
  const { toast, fail, confirm } = useFeedback();
  const [selected, setSelected] = useState<Set<string>>(new Set());
  const [progress, setProgress] = useState<Progress | null>(null);
  const [anchor, setAnchor] = useState<string | null>(null);
  const [copying, setCopying] = useState<string[] | null>(null);
  const [menu, setMenu] = useState<FileEntry | null>(null);

  const deletable = (entry: FileEntry) => canWrite && (!isJar(entry.name) || canPlugins);
  // Selecting is for deleting and copying; copying only needs read access.
  const selectable = (entry: FileEntry) => !!source || deletable(entry);
  const selecting = !!source || canWrite;

  useEffect(() => {
    setSelected(new Set());
    setAnchor(null);
  }, [base, path]);

  /** Click toggles one entry; shift-click selects the range from the last clicked entry. */
  const toggle = (entry: FileEntry, shift: boolean) => {
    const list = (entries ?? []).filter(selectable);
    const next = new Set(selected);
    const from = anchor ? list.findIndex((e) => e.path === anchor) : -1;
    const to = list.findIndex((e) => e.path === entry.path);
    if (shift && from >= 0 && to >= 0) {
      const on = !selected.has(entry.path);
      list.slice(Math.min(from, to), Math.max(from, to) + 1).forEach((e) => (on ? next.add(e.path) : next.delete(e.path)));
    } else if (next.has(entry.path)) {
      next.delete(entry.path);
    } else {
      next.add(entry.path);
    }
    setSelected(next);
    setAnchor(entry.path);
  };

  const removeSelected = async () => {
    const targets = (entries ?? []).filter((e) => selected.has(e.path) && deletable(e));
    if (!targets.length) return;
    const folders = targets.filter((e) => e.directory).length;
    const ok = await confirm({
      title: `${targets.length} Einträge löschen?`,
      text: (
        <>
          {targets.slice(0, 6).map((e) => e.name).join(", ")}
          {targets.length > 6 ? ` und ${targets.length - 6} weitere` : ""} werden endgültig gelöscht
          {folders ? ` – ${folders === 1 ? "der Ordner" : `${folders} Ordner`} mit allem Inhalt` : ""}.
        </>
      ),
      confirm: `${targets.length} löschen`,
      danger: true,
    });
    if (!ok) return;
    const failed: string[] = [];
    for (const entry of targets) {
      try {
        await api.del(`${base}/files?path=${enc(entry.path)}`);
        if (open?.path === entry.path || open?.path.startsWith(entry.path + "/")) setOpen(null);
      } catch {
        failed.push(entry.name);
      }
    }
    setSelected(new Set(failed.length ? targets.filter((e) => failed.includes(e.name)).map((e) => e.path) : []));
    if (failed.length) fail(new Error(`Nicht gelöscht: ${failed.join(", ")}`));
    if (failed.length < targets.length) toast(`${targets.length - failed.length} Einträge gelöscht`);
    load();
  };

  const load = useCallback(async () => {
    try {
      setEntries(await api.get<FileEntry[]>(`${base}/files?path=${enc(path)}`));
      setError(null);
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e));
      setEntries([]);
    }
  }, [base, path]);

  useEffect(() => {
    load();
  }, [load]);

  useEffect(() => {
    setPath("");
    setOpen(null);
  }, [base]);

  const openFile = async (entry: FileEntry) => {
    if (open && open.content !== open.original) {
      const ok = await confirm({ title: "Änderungen verwerfen?", text: `${open.path} wurde noch nicht gespeichert.`, confirm: "Verwerfen", danger: true });
      if (!ok) return;
    }
    try {
      const file = await api.get<{ path: string; content?: string; binary: boolean }>(`${base}/files/content?path=${enc(entry.path)}`);
      setOpen({ path: file.path, content: file.content ?? "", original: file.content ?? "", binary: file.binary });
    } catch (e) {
      fail(e);
    }
  };

  const save = async () => {
    if (!open) return;
    try {
      await api.putText(`${base}/files/content?path=${enc(open.path)}`, open.content);
      setOpen({ ...open, original: open.content });
      toast(`${open.path} gespeichert`);
      load();
    } catch (e) {
      fail(e);
    }
  };

  const upload = async (items: UploadItem[]) => {
    if (!items.length) return;
    if (items.some((item) => isJar(item.file.name)) && !canPlugins) {
      fail(new Error("Für .jar-Dateien fehlt die Plugin-Berechtigung"));
      return;
    }
    const total = items.reduce((sum, item) => sum + item.file.size, 0);
    const folder = items.find((item) => item.path.includes("/"))?.path.split("/")[0];
    const label = folder ? `${folder} wird hochgeladen` : items.length === 1 ? `${items[0].file.name} wird hochgeladen` : `${items.length} Dateien werden hochgeladen`;
    let done = 0;
    let doneFiles = 0;
    setProgress({ label, loaded: 0, total, files: [0, items.length] });
    try {
      // Large folders go up in several requests (the server accepts up to 80 MB per request).
      for (const batch of batches(items)) {
        const batchBytes = batch.reduce((sum, item) => sum + item.file.size, 0);
        await api.upload(
          `${base}/files/upload?path=${enc(path)}`,
          batch.map((item) => item.file),
          "files",
          batch.map((item) => item.path),
          (loaded, sent) => {
            // The request also carries form overhead – scale it to the file bytes of this batch.
            const part = sent > 0 ? (loaded / sent) * batchBytes : 0;
            setProgress({ label, loaded: done + part, total, files: [doneFiles, items.length], finishing: sent > 0 && loaded >= sent });
          },
        );
        done += batchBytes;
        doneFiles += batch.length;
        setProgress({ label, loaded: done, total, files: [doneFiles, items.length] });
      }
      const folders = new Set(items.filter((item) => item.path.includes("/")).map((item) => item.path.split("/")[0]));
      toast(
        folders.size
          ? `${folders.size === 1 ? `Ordner ${[...folders][0]}` : `${folders.size} Ordner`} mit ${items.length} Dateien hochgeladen`
          : `${items.length} Datei${items.length === 1 ? "" : "en"} hochgeladen`,
      );
      load();
    } catch (e) {
      fail(e);
    } finally {
      setProgress(null);
    }
  };

  const remove = async (entry: FileEntry) => {
    const ok = await confirm({
      title: `${entry.directory ? "Ordner" : "Datei"} löschen?`,
      text: (
        <>
          <code>{entry.path}</code> wird endgültig gelöscht{entry.directory ? " – mit allem Inhalt" : ""}.
        </>
      ),
      confirm: "Löschen",
      danger: true,
    });
    if (!ok) return;
    try {
      await api.del(`${base}/files?path=${enc(entry.path)}`);
      if (open?.path === entry.path) setOpen(null);
      toast(`${entry.name} gelöscht`);
      load();
    } catch (e) {
      fail(e);
    }
  };

  const submitPrompt = async () => {
    if (!prompt) return;
    const name = promptValue.trim();
    if (!name) return;
    try {
      if (prompt.kind === "mkdir") {
        await api.post(`${base}/files/mkdir`, { path: path ? `${path}/${name}` : name });
      } else if (prompt.kind === "file") {
        const target = path ? `${path}/${name}` : name;
        await api.putText(`${base}/files/content?path=${enc(target)}`, "");
        setOpen({ path: target, content: "", original: "", binary: false });
      } else if (prompt.entry) {
        const to = parent(prompt.entry.path) ? `${parent(prompt.entry.path)}/${name}` : name;
        await api.post(`${base}/files/rename`, { from: prompt.entry.path, to });
      }
      setPrompt(null);
      load();
    } catch (e) {
      fail(e);
    }
  };

  const onDrop = (e: DragEvent) => {
    e.preventDefault();
    setDragging(false);
    if (!canWrite) return;
    // Entries must be taken synchronously – the browser empties dataTransfer after the event.
    const entries = Array.from(e.dataTransfer.items)
      .map((item) => item.webkitGetAsEntry?.())
      .filter((entry): entry is FileSystemEntry => !!entry);
    if (entries.length) {
      // Reading a big folder from disk takes a moment – show that something happens.
      setProgress({ label: "Dateien werden gelesen", loaded: 0, total: 0 });
      Promise.all(entries.map((entry) => walk(entry, "")))
        .then((nested) => upload(nested.flat()))
        .catch((err) => {
          setProgress(null);
          fail(err);
        });
    } else if (e.dataTransfer.files.length) {
      upload(fromFileList(e.dataTransfer.files));
    }
  };

  const parts = path ? path.split("/") : [];
  const dirty = open && open.content !== open.original;

  return (
    <div className={`files${open ? " editing" : ""}`}>
      <div
        className={dragging ? "dropzone" : ""}
        onDragOver={(e) => {
          if (!canWrite) return;
          e.preventDefault();
          setDragging(true);
        }}
        onDragLeave={() => setDragging(false)}
        onDrop={onDrop}
      >
        <div className="row" style={{ marginBottom: 10 }}>
          <div className="path">
            <button onClick={() => setPath("")}>{label}</button>
            {parts.map((part, i) => (
              <span key={i}>
                <span className="sep">/</span>
                <button onClick={() => setPath(parts.slice(0, i + 1).join("/"))}>{part}</button>
              </span>
            ))}
          </div>
          <span className="spacer" />
          {canWrite && (
            <>
              <button className="btn small" onClick={() => { setPrompt({ kind: "file" }); setPromptValue(""); }}>
                Neue Datei
              </button>
              <button className="btn small" onClick={() => { setPrompt({ kind: "mkdir" }); setPromptValue(""); }}>
                Neuer Ordner
              </button>
              <button className="btn small" onClick={() => uploadRef.current?.click()}>
                Dateien hochladen
              </button>
              <button className="btn small" onClick={() => folderRef.current?.click()}>
                Ordner hochladen
              </button>
              <input
                ref={uploadRef}
                type="file"
                multiple
                hidden
                onChange={(e) => {
                  if (e.target.files) upload(fromFileList(e.target.files));
                  e.target.value = "";
                }}
              />
              <input
                ref={(el) => {
                  folderRef.current = el;
                  el?.setAttribute("webkitdirectory", "");
                }}
                type="file"
                hidden
                onChange={(e) => {
                  if (e.target.files) upload(fromFileList(e.target.files));
                  e.target.value = "";
                }}
              />
            </>
          )}
          {archive && (
            <a className="btn small" href={`${base}/archive`} download>
              Als Zip
            </a>
          )}
          {archive && canPlugins && (
            <>
              <button className="btn small" onClick={() => importRef.current?.click()}>
                Zip importieren
              </button>
              <input
                ref={importRef}
                type="file"
                accept=".zip"
                hidden
                onChange={async (e) => {
                  const file = e.target.files?.[0];
                  if (!file) return;
                  const label = `${file.name} wird hochgeladen`;
                  setProgress({ label, loaded: 0, total: file.size });
                  try {
                    await api.upload(`${base}/archive?path=${enc(path)}`, [file], "file", undefined, (loaded, sent) =>
                      setProgress(
                        sent > 0 && loaded >= sent
                          ? { label: `${file.name} wird entpackt`, loaded: file.size, total: file.size, finishing: true }
                          : { label, loaded: sent > 0 ? (loaded / sent) * file.size : 0, total: file.size },
                      ),
                    );
                    toast("Archiv entpackt");
                    load();
                  } catch (err) {
                    fail(err);
                  } finally {
                    setProgress(null);
                  }
                }}
              />
            </>
          )}
        </div>
        <UploadProgress progress={progress} />
        {error && <p className="muted">{error}</p>}
        {selected.size > 0 && (
          <div className="selection-bar">
            <span>{selected.size} ausgewählt</span>
            <button className="btn ghost small" onClick={() => setSelected(new Set())}>
              Auswahl aufheben
            </button>
            <span className="spacer" />
            {source && (
              <button className="btn small" onClick={() => setCopying([...selected])}>
                Kopieren nach …
              </button>
            )}
            {(() => {
              const count = (entries ?? []).filter((e) => selected.has(e.path) && deletable(e)).length;
              return count > 0 ? (
                <button className="btn danger small" onClick={removeSelected}>
                  {count} löschen
                </button>
              ) : null;
            })()}
          </div>
        )}
        <div className="table-wrap">
          <table className="table file-table">
            <thead>
              <tr>
                {selecting && (
                  <th className="select-col">
                    {(() => {
                      const all = (entries ?? []).filter(selectable);
                      const count = all.filter((e) => selected.has(e.path)).length;
                      return (
                        <input
                          type="checkbox"
                          aria-label="Alle auswählen"
                          disabled={all.length === 0}
                          checked={all.length > 0 && count === all.length}
                          ref={(el) => {
                            if (el) el.indeterminate = count > 0 && count < all.length;
                          }}
                          onChange={(e) => setSelected(new Set(e.target.checked ? all.map((x) => x.path) : []))}
                        />
                      );
                    })()}
                  </th>
                )}
                <th>Name</th>
                <th className="right hide-mobile">Größe</th>
                <th className="hide-mobile">Geändert</th>
                <th />
              </tr>
            </thead>
            <tbody>
              {path && (
                <tr className="clickable" onClick={() => setPath(parent(path))}>
                  <td colSpan={selecting ? 5 : 4}>
                    <span className="file-row">
                      <span className="ico">↰</span> Eine Ebene höher
                    </span>
                  </td>
                </tr>
              )}
              {entries?.map((entry) => (
                <tr
                  key={entry.path}
                  className="clickable"
                  onClick={() => (entry.directory ? setPath(entry.path) : openFile(entry))}
                  style={open?.path === entry.path || selected.has(entry.path) ? { background: "var(--raise)" } : undefined}
                >
                  {selecting && (
                    <td
                      className="select-col"
                      onClick={(e) => {
                        e.stopPropagation();
                        if (selectable(entry)) toggle(entry, e.shiftKey);
                      }}
                    >
                      <input
                        type="checkbox"
                        aria-label={`${entry.name} auswählen`}
                        disabled={!selectable(entry)}
                        checked={selected.has(entry.path)}
                        onClick={(e) => e.stopPropagation()}
                        onChange={(e) => toggle(entry, (e.nativeEvent as MouseEvent).shiftKey)}
                      />
                    </td>
                  )}
                  <td>
                    <span className="file-row">
                      <span className="ico">{entry.directory ? "▸" : isJar(entry.name) ? "◆" : "·"}</span>
                      <span className="file-name">
                        <span style={{ fontWeight: entry.directory ? 600 : 400 }}>{entry.name}</span>
                        <span className="file-meta">
                          {entry.directory ? "" : `${bytes(entry.size)} · `}
                          {dateTime(entry.modified)}
                        </span>
                      </span>
                    </span>
                  </td>
                  <td className="right muted nowrap hide-mobile">{entry.directory ? "" : bytes(entry.size)}</td>
                  <td className="muted nowrap hide-mobile">{dateTime(entry.modified)}</td>
                  <td className="actions" onClick={(e) => e.stopPropagation()}>
                    <button className="btn ghost small only-mobile row-menu" aria-label={`Aktionen für ${entry.name}`} onClick={() => setMenu(entry)}>
                      ⋯
                    </button>
                    <span className="hide-mobile">
                    {!entry.directory && (
                      <a className="btn ghost small" href={`${base}/files/download?path=${enc(entry.path)}`}>
                        Laden
                      </a>
                    )}
                    {canWrite && (!isJar(entry.name) || canPlugins) && (
                      <>
                        <button className="btn ghost small" onClick={() => { setPrompt({ kind: "rename", entry }); setPromptValue(entry.name); }}>
                          Umbenennen
                        </button>
                        <button className="btn ghost small" onClick={() => remove(entry)}>
                          Löschen
                        </button>
                      </>
                    )}
                    </span>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
          {entries && entries.length === 0 && !error && (
            <Empty title="Dieser Ordner ist leer">
              {canWrite ? "Dateien hierher ziehen oder hochladen." : undefined}
            </Empty>
          )}
        </div>
      </div>

      {open && (
        <div className="editor">
          <div className="editor-head">
            <span style={{ flex: 1, overflow: "hidden", textOverflow: "ellipsis" }}>
              {open.path}
              {dirty ? " ●" : ""}
            </span>
            {canWrite && !open.binary && (
              <button className="btn primary small" onClick={save} disabled={!dirty}>
                Speichern
              </button>
            )}
            <button className="btn ghost small" onClick={() => setOpen(null)}>
              Schließen
            </button>
          </div>
          {open.binary ? (
            <Empty title="Binärdatei">Diese Datei kann nicht im Editor angezeigt werden. Lade sie herunter.</Empty>
          ) : (
            <Suspense fallback={<div className="editor-body" />}>
              <CodeEditor
                path={open.path}
                value={open.content}
                readOnly={!canWrite}
                onChange={(content) => setOpen((o) => (o ? { ...o, content } : o))}
                onSave={save}
              />
            </Suspense>
          )}
        </div>
      )}

      {copying && source && (
        <CopyDialog
          source={source}
          paths={copying}
          folder={path}
          onClose={() => setCopying(null)}
          onDone={() => setSelected(new Set())}
        />
      )}

      {menu && (
        <Modal title={menu.name} onClose={() => setMenu(null)}>
          <div className="action-sheet">
            {menu.directory ? (
              <button className="btn" onClick={() => { setPath(menu.path); setMenu(null); }}>Öffnen</button>
            ) : (
              <>
                <button className="btn" onClick={() => { openFile(menu); setMenu(null); }}>Öffnen</button>
                <a className="btn" href={`${base}/files/download?path=${enc(menu.path)}`} onClick={() => setMenu(null)}>Herunterladen</a>
              </>
            )}
            {source && (
              <button className="btn" onClick={() => { setCopying([menu.path]); setMenu(null); }}>Kopieren nach …</button>
            )}
            {selectable(menu) && (
              <button className="btn" onClick={() => { toggle(menu, false); setMenu(null); }}>
                {selected.has(menu.path) ? "Auswahl entfernen" : "Auswählen"}
              </button>
            )}
            {deletable(menu) && (
              <>
                <button className="btn" onClick={() => { setPrompt({ kind: "rename", entry: menu }); setPromptValue(menu.name); setMenu(null); }}>Umbenennen</button>
                <button className="btn danger" onClick={() => { const e = menu; setMenu(null); remove(e); }}>Löschen</button>
              </>
            )}
          </div>
        </Modal>
      )}

      {prompt && (
        <Modal
          title={prompt.kind === "mkdir" ? "Neuer Ordner" : prompt.kind === "file" ? "Neue Datei" : "Umbenennen"}
          onClose={() => setPrompt(null)}
          footer={
            <>
              <button className="btn ghost" onClick={() => setPrompt(null)}>
                Abbrechen
              </button>
              <button className="btn primary" onClick={submitPrompt}>
                {prompt.kind === "rename" ? "Umbenennen" : "Anlegen"}
              </button>
            </>
          }
        >
          <Field label="Name" hint={path ? `In ${label}/${path}` : `In ${label}`}>
            <input value={promptValue} onChange={(e) => setPromptValue(e.target.value)} onKeyDown={(e) => e.key === "Enter" && submitPrompt()} />
          </Field>
        </Modal>
      )}
    </div>
  );
}
