import { useState } from "react";
import { Link, useNavigate, useParams } from "react-router-dom";
import { api, enc, type Task, type TemplateInfo } from "../api";
import { useCan } from "../auth";
import { bytes, relTime } from "../format";
import FileManager from "../components/FileManager";
import PluginList from "../components/PluginList";
import { Empty, Field, Modal, PageHeader, Tabs, useFeedback, useLoad } from "../ui";

export default function Templates() {
  const { data, reload } = useLoad(() => api.get<TemplateInfo[]>("/api/templates"));
  const { can } = useCan();
  const navigate = useNavigate();
  const { toast, fail } = useFeedback();
  const [creating, setCreating] = useState(false);
  const [name, setName] = useState("");

  const create = async () => {
    try {
      await api.post("/api/templates", { name });
      toast(`Template ${name} angelegt`);
      setCreating(false);
      reload();
      navigate(`/templates/${enc(name)}`);
    } catch (e) {
      fail(e);
    }
  };

  return (
    <>
      <PageHeader
        title="Templates"
        sub="Ordner mit Plugins und Konfigurationen, die beim Start in die Services kopiert werden."
        actions={
          can("templates.manage") && (
            <button className="btn primary" onClick={() => { setName(""); setCreating(true); }}>
              Template anlegen
            </button>
          )
        }
      />
      <div className="table-wrap">
        <table className="table" data-mh="2 3 6">
          <thead>
            <tr>
              <th>Template</th>
              <th>Genutzt von</th>
              <th className="right">Plugins</th>
              <th className="right">Dateien</th>
              <th className="right">Größe</th>
              <th>Geändert</th>
            </tr>
          </thead>
          <tbody>
            {(data ?? []).map((t) => (
              <tr key={t.name} className="clickable" onClick={() => navigate(`/templates/${enc(t.name)}`)}>
                <td className="name">{t.name}</td>
                <td>
                  {t.name.startsWith("global-") ? (
                    <span className="muted">alle {t.name === "global-proxy" ? "Proxies" : "Server"} (Standard)</span>
                  ) : t.usedBy.length ? (
                    t.usedBy.join(", ")
                  ) : (
                    <span className="faint">nicht genutzt</span>
                  )}
                </td>
                <td className="right">{t.plugins}</td>
                <td className="right">{t.files}</td>
                <td className="right nowrap">{bytes(t.size)}</td>
                <td className="muted">{relTime(t.modified)}</td>
              </tr>
            ))}
          </tbody>
        </table>
        {data && data.length === 0 && <Empty title="Keine Templates" />}
      </div>
      {creating && (
        <Modal
          title="Template anlegen"
          onClose={() => setCreating(false)}
          footer={
            <>
              <button className="btn ghost" onClick={() => setCreating(false)}>
                Abbrechen
              </button>
              <button className="btn primary" onClick={create}>
                Anlegen
              </button>
            </>
          }
        >
          <Field label="Name" hint="Buchstaben, Zahlen, _ und -">
            <input value={name} onChange={(e) => setName(e.target.value)} onKeyDown={(e) => e.key === "Enter" && create()} />
          </Field>
        </Modal>
      )}
    </>
  );
}

export function TemplateDetail() {
  const { name = "" } = useParams();
  const { can } = useCan();
  const navigate = useNavigate();
  const { toast, fail, confirm } = useFeedback();
  const [tab, setTab] = useState<"files" | "plugins">("files");
  const tasks = useLoad(() => api.get<Task[]>("/api/tasks"));
  const users = (tasks.data ?? []).filter((t) => t.templates.includes(name));
  const proxyTemplate = name === "global-proxy" || users.some((t) => t.environment === "VELOCITY" || t.environment === "BUNGEECORD");
  const platform = proxyTemplate
    ? users.some((t) => t.environment === "BUNGEECORD") ? "bungeecord" : "velocity"
    : users.some((t) => t.environment === "FABRIC") ? "fabric" : "paper";

  const remove = async () => {
    const ok = await confirm({ title: `Template ${name} löschen?`, text: "Alle Dateien darin werden gelöscht.", confirm: "Löschen", danger: true });
    if (!ok) return;
    try {
      await api.del(`/api/templates/${enc(name)}`);
      toast(`${name} gelöscht`);
      navigate("/templates");
    } catch (e) {
      fail(e);
    }
  };

  return (
    <>
      <PageHeader
        crumb={<Link to="/templates">Templates</Link>}
        title={name}
        sub={users.length ? `Genutzt von ${users.map((t) => t.name).join(", ")}` : name.startsWith("global-") ? "Wird automatisch neuen Tasks hinzugefügt." : "Von keinem Task genutzt."}
        actions={
          can("templates.manage") && !name.startsWith("global-") && (
            <button className="btn danger" onClick={remove}>
              Löschen
            </button>
          )
        }
      />
      <Tabs
        value={tab}
        onChange={setTab}
        tabs={[
          { id: "files", label: "Dateien" },
          { id: "plugins", label: "Plugins" },
        ]}
      />
      {tab === "files" ? (
        <FileManager
          base={`/api/templates/${enc(name)}`}
          label={name}
          source={{ kind: "template", name }}
          archive
          canWrite={can("templates.edit", name)}
          canPlugins={can("templates.plugins", name)}
        />
      ) : (
        <PluginList
          base={`/api/templates/${enc(name)}`}
          canManage={can("templates.plugins", name)}
          target={{ type: "template", name, platform }}
          note="Plugins im Template landen in jedem neu gestarteten Service."
        />
      )}
    </>
  );
}
