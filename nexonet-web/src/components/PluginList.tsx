import { useRef } from "react";
import { Link } from "react-router-dom";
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
              onChange={(e) => e.target.files && run(() => api.upload(`${base}/plugins/upload`, e.target.files!), "Plugin hochgeladen")}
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
      {data && data.length > 0 && (
        <div className="table-wrap">
          <table className="table">
            <thead>
              <tr>
                <th>Plugin</th>
                <th>Version</th>
                <th>Plattform</th>
                <th>Datei</th>
                <th />
              </tr>
            </thead>
            <tbody>
              {data.map((plugin) => (
                <tr key={plugin.file} style={plugin.enabled ? undefined : { opacity: 0.55 }}>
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
