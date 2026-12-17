import { useEffect, useRef, useState } from "react";
import { Link } from "react-router-dom";
import UploadProgress, { type Progress } from "./UploadProgress";
import { api, enc, type PluginInfo } from "../api";
import { bytes } from "../format";
import { Empty, Loading, useFeedback, useLoad } from "../ui";

/** Installed plugins of a template or service, with enable/disable, delete and upload. */
export default function PluginList({
  base,
  canManage,
  target,
  note,
}: {
  base: string;
  canManage: boolean;
  target: { type: "template" | "service"; name: string; platform: string };
  note?: string;
}) {
  const { data, loading, error, reload } = useLoad(() => api.get<PluginInfo[]>(`${base}/plugins`), [base]);
  const uploadRef = useRef<HTMLInputElement>(null);
  const { toast, fail, confirm } = useFeedback();

  const [selected, setSelected] = useState<Set<string>>(new Set());
  const [progress, setProgress] = useState<Progress | null>(null);
  const [anchor, setAnchor] = useState<string | null>(null);
  const selectable = (data ?? []).filter((p) => canManage && !p.managed);

  useEffect(() => setSelected(new Set()), [base]);

  const toggle = (file: string, shift: boolean) => {
    const next = new Set(selected);
    const from = anchor ? selectable.findIndex((p) => p.file === anchor) : -1;
    const to = selectable.findIndex((p) => p.file === file);
    if (shift && from >= 0 && to >= 0) {
      const on = !selected.has(file);
      selectable.slice(Math.min(from, to), Math.max(from, to) + 1).forEach((p) => (on ? next.add(p.file) : next.delete(p.file)));
    } else if (next.has(file)) next.delete(file);
    else next.add(file);
    setSelected(next);
    setAnchor(file);
  };

  const removeSelected = async () => {
    const targets = selectable.filter((p) => selected.has(p.file));
    if (!targets.length) return;
    const ok = await confirm({
      title: `${targets.length} Plugins löschen?`,
      text: `${targets.slice(0, 6).map((p) => p.name).join(", ")}${targets.length > 6 ? ` und ${targets.length - 6} weitere` : ""} werden gelöscht. Ihre Config-Ordner bleiben erhalten.`,
      confirm: `${targets.length} löschen`,
      danger: true,
    });
    if (!ok) return;
    const failed: string[] = [];
    for (const plugin of targets) {
      try {
        await api.del(`${base}/plugins?file=${enc(plugin.file)}`);
      } catch {
        failed.push(plugin.file);
      }
    }
    setSelected(new Set(failed));
    if (failed.length) fail(new Error(`Nicht gelöscht: ${failed.join(", ")}`));
    if (failed.length < targets.length) toast(`${targets.length - failed.length} Plugins gelöscht`);
    reload();
  };

  const run = async (action: () => Promise<unknown>, message: string) => {
    try {
      await action();
      toast(message);
      reload();
    } catch (e) {
      fail(e);
    }
  };

  return (
    <div>
      <div className="row" style={{ marginBottom: 12 }}>
        <span className="muted small">{note}</span>
        <span className="spacer" />
        {canManage && (
          <>
            <Link
              className="btn small"
              to={`/marketplace?target=${target.type}&name=${enc(target.name)}&platform=${target.platform}`}
            >
              Aus dem Marktplatz
            </Link>
            <button className="btn small" onClick={() => uploadRef.current?.click()}>
              Jar hochladen
            </button>
            <input
              ref={uploadRef}
              type="file"
              accept=".jar"
              multiple
              hidden
              onChange={(e) => {
                const files = e.target.files ? Array.from(e.target.files) : [];
                if (!files.length) return;
                const total = files.reduce((sum, f) => sum + f.size, 0);
                const label = files.length === 1 ? `${files[0].name} wird hochgeladen` : `${files.length} Plugins werden hochgeladen`;
                setProgress({ label, loaded: 0, total });
                run(
                  () =>
                    api
                      .upload(`${base}/plugins/upload`, files, "files", undefined, (loaded, sent) =>
                        setProgress({ label, loaded: sent > 0 ? (loaded / sent) * total : 0, total, finishing: sent > 0 && loaded >= sent }),
                      )
                      .finally(() => setProgress(null)),
                  files.length === 1 ? "Plugin hochgeladen" : `${files.length} Plugins hochgeladen`,
                );
                e.target.value = "";
              }}
            />
          </>
        )}
      </div>
      {loading && !data && <Loading what="Lade Plugins" />}
      {error && <p className="muted">{error}</p>}
      {data && data.length === 0 && (
        <div className="panel">
          <Empty title="Noch keine Plugins">Lade eine Jar hoch oder installiere eins aus dem Marktplatz.</Empty>
        </div>
      )}
      <UploadProgress progress={progress} />
      {selected.size > 0 && (
        <div className="selection-bar">
          <span>{selected.size} ausgewählt</span>
          <button className="btn ghost small" onClick={() => setSelected(new Set())}>
            Auswahl aufheben
          </button>
          <span className="spacer" />
          <button className="btn danger small" onClick={removeSelected}>
            {selected.size} löschen
          </button>
        </div>
      )}
      {data && data.length > 0 && (
        <div className="table-wrap">
          <table className="table">
            <thead>
              <tr>
                {canManage && (
                  <th className="select-col">
                    <input
                      type="checkbox"
                      aria-label="Alle auswählen"
                      disabled={selectable.length === 0}
                      checked={selectable.length > 0 && selectable.every((p) => selected.has(p.file))}
                      ref={(el) => {
                        if (el) el.indeterminate = selected.size > 0 && selected.size < selectable.length;
                      }}
                      onChange={(e) => setSelected(new Set(e.target.checked ? selectable.map((p) => p.file) : []))}
                    />
                  </th>
                )}
                <th>Plugin</th>
                <th>Version</th>
                <th>Plattform</th>
                <th>Datei</th>
                <th />
              </tr>
            </thead>
            <tbody>
              {data.map((plugin) => (
                <tr
                  key={plugin.file}
                  style={{
                    opacity: plugin.enabled ? undefined : 0.55,
                    background: selected.has(plugin.file) ? "var(--raise)" : undefined,
                  }}
                >
                  {canManage && (
                    <td className="select-col">
                      <input
                        type="checkbox"
                        aria-label={`${plugin.name} auswählen`}
                        disabled={plugin.managed}
                        checked={selected.has(plugin.file)}
                        onChange={(e) => toggle(plugin.file, (e.nativeEvent as MouseEvent).shiftKey)}
                      />
                    </td>
                  )}
                  <td>
                    <div className="name">{plugin.name}</div>
                    {plugin.description && <div className="muted small">{plugin.description}</div>}
                  </td>
                  <td className="nowrap">{plugin.version}</td>
                  <td>{plugin.platform}</td>
                  <td className="muted small">
                    <code>{plugin.file}</code> · {bytes(plugin.size)}
                  </td>
                  <td className="actions">
                    {plugin.managed ? (
                      <span className="tag yellow" title="Wird von NexoNet bei jedem Start eingesetzt">
                        NexoNet
                      </span>
                    ) : (
                      canManage && (
                        <>
                          <button
                            className="btn ghost small"
                            onClick={() =>
                              run(
                                () => api.post(`${base}/plugins/toggle`, { file: plugin.file }),
                                plugin.enabled ? `${plugin.name} deaktiviert` : `${plugin.name} aktiviert`,
                              )
                            }
                          >
                            {plugin.enabled ? "Deaktivieren" : "Aktivieren"}
                          </button>
                          <button
                            className="btn ghost small"
                            onClick={async () => {
                              if (
                                await confirm({
                                  title: "Plugin löschen?",
                                  text: `${plugin.file} wird gelöscht.`,
                                  confirm: "Löschen",
                                  danger: true,
                                })
                              )
                                run(() => api.del(`${base}/plugins?file=${enc(plugin.file)}`), `${plugin.name} gelöscht`);
                            }}
                          >
                            Löschen
                          </button>
                        </>
                      )
                    )}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </div>
  );
}
