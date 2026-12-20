import { useMemo, useState } from "react";
import { api, type PermissionDef, type Role, type Task, type TemplateInfo } from "../api";
import { Field, PageHeader, useFeedback, useLoad } from "../ui";

interface Selection {
  /** "all" = without scope, "some" = only for the listed scopes */
  mode: "none" | "all" | "some";
  scopes: string[];
}

function parse(permissions: string[], defs: PermissionDef[]): Record<string, Selection> {
  const result: Record<string, Selection> = {};
  for (const def of defs) result[def.key] = { mode: "none", scopes: [] };
  for (const grant of permissions) {
    if (grant === "*") {
      for (const def of defs) result[def.key] = { mode: "all", scopes: [] };
      continue;
    }
    const at = grant.indexOf("@");
    const key = at < 0 ? grant : grant.slice(0, at);
    const scope = at < 0 ? null : grant.slice(at + 1);
    const matching = key.endsWith(".*") ? defs.filter((d) => d.key.startsWith(key.slice(0, -1))) : defs.filter((d) => d.key === key);
    for (const def of matching) {
      const current = result[def.key];
      if (scope === null) result[def.key] = { mode: "all", scopes: [] };
      else if (current.mode !== "all") result[def.key] = { mode: "some", scopes: [...new Set([...current.scopes, scope])] };
    }
  }
  return result;
}

function build(selection: Record<string, Selection>): string[] {
  const grants: string[] = [];
  for (const [key, sel] of Object.entries(selection)) {
    if (sel.mode === "all") grants.push(key);
    if (sel.mode === "some") sel.scopes.forEach((s) => grants.push(`${key}@${s}`));
  }
  return grants;
}

export default function Roles() {
  const roles = useLoad(() => api.get<Role[]>("/api/roles"));
  const defs = useLoad(() => api.get<PermissionDef[]>("/api/permissions"));
  const tasks = useLoad(() => api.get<Task[]>("/api/tasks").catch(() => [] as Task[]));
  const templates = useLoad(() => api.get<TemplateInfo[]>("/api/templates").catch(() => [] as TemplateInfo[]));
  const [selected, setSelected] = useState<Role | "new" | null>(null);

  return (
    <>
      <PageHeader
        title="Rollen"
        sub="Rechte lassen sich für alle oder nur für einzelne Tasks und Templates vergeben – z. B. Konsole nur für die Lobby."
        actions={
          <button className="btn primary" onClick={() => setSelected("new")}>
            Rolle anlegen
          </button>
        }
      />
      <div className="split" style={{ gridTemplateColumns: "minmax(220px, 0.5fr) minmax(0, 1.5fr)" }}>
        <div className="table-wrap" style={{ alignSelf: "start" }}>
          <table className="table">
            <tbody>
              {(roles.data ?? []).map((role) => (
                <tr
                  key={role.id}
                  className="clickable"
                  onClick={() => setSelected(role)}
                  style={selected !== "new" && selected?.id === role.id ? { background: "var(--raise)" } : undefined}
                >
                  <td>
                    <span className="state">
                      <span className="lamp" style={{ background: role.color }} />
                      <span className="name">{role.name}</span>
                    </span>
                    <div className="muted small">{role.description || `${role.permissions.length} Rechte`}</div>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
        <div>
          {selected && defs.data ? (
            <RoleEditor
              key={selected === "new" ? "new" : selected.id}
              role={selected === "new" ? null : selected}
              defs={defs.data}
              tasks={(tasks.data ?? []).map((t) => t.name)}
              categories={[...new Set((tasks.data ?? []).map((t) => t.category ?? "").filter(Boolean))].map((c) => `#${c}`)}
              templates={(templates.data ?? []).map((t) => t.name)}
              onSaved={(role) => {
                roles.reload();
                setSelected(role);
              }}
              onDeleted={() => {
                roles.reload();
                setSelected(null);
              }}
            />
          ) : (
            <p className="muted">Wähle links eine Rolle aus oder lege eine neue an.</p>
          )}
        </div>
      </div>
    </>
  );
}

function RoleEditor({
  role,
  defs,
  tasks,
  categories,
  templates,
  onSaved,
  onDeleted,
}: {
  role: Role | null;
  defs: PermissionDef[];
  tasks: string[];
  /** "#Freunde" – every task of a category, also later ones */
  categories: string[];
  templates: string[];
  onSaved: (role: Role) => void;
  onDeleted: () => void;
}) {
  const { toast, fail, confirm } = useFeedback();
  const [name, setName] = useState(role?.name ?? "");
  const [description, setDescription] = useState(role?.description ?? "");
  const [color, setColor] = useState(role?.color ?? "#8fa39a");
  const [selection, setSelection] = useState(() => parse(role?.permissions ?? [], defs));
  const [scopeInput, setScopeInput] = useState<Record<string, string>>({});
  const admin = role?.permissions.includes("*") ?? false;
  const groups = useMemo(() => [...new Set(defs.map((d) => d.group))], [defs]);

  const update = (key: string, sel: Selection) => setSelection({ ...selection, [key]: sel });

  const save = async () => {
    const body = { name, description, color, permissions: admin ? ["*"] : build(selection) };
    try {
      const saved = role ? await api.put<Role>(`/api/roles/${role.id}`, body) : await api.post<Role>("/api/roles", body);
      toast(`Rolle ${saved.name} gespeichert`);
      onSaved(saved);
    } catch (e) {
      fail(e);
    }
  };

  const remove = async () => {
    if (!role) return;
    if (!(await confirm({ title: `Rolle ${role.name} löschen?`, text: "Benutzer verlieren die Rechte dieser Rolle.", confirm: "Löschen", danger: true }))) return;
    try {
      await api.del(`/api/roles/${role.id}`);
      toast("Rolle gelöscht");
      onDeleted();
    } catch (e) {
      fail(e);
    }
  };

  return (
    <div className="panel">
      <div className="panel-body" style={{ display: "flex", flexDirection: "column", gap: 16 }}>
        <div className="grid-3" style={{ gridTemplateColumns: "1fr 2fr 90px" }}>
          <Field label="Name">
            <input value={name} onChange={(e) => setName(e.target.value)} disabled={role?.system} />
          </Field>
          <Field label="Beschreibung">
            <input value={description} onChange={(e) => setDescription(e.target.value)} />
          </Field>
          <Field label="Farbe">
            <input type="color" value={color} onChange={(e) => setColor(e.target.value)} style={{ padding: 2 }} />
          </Field>
        </div>
        {admin ? (
          <p className="muted">Diese Systemrolle hat alle Rechte und lässt sich nicht einschränken.</p>
        ) : (
          groups.map((group) => (
            <div className="perm-group" key={group}>
              <h3>{group}</h3>
              {defs
                .filter((d) => d.group === group)
                .map((def) => {
                  const sel = selection[def.key];
                  const options = def.scope === "TASK" ? [...categories, ...tasks] : def.scope === "TEMPLATE" ? [...categories, ...templates] : [];
                  return (
                    <div className="perm" key={def.key}>
                      <input
                        type="checkbox"
                        aria-label={def.description}
                        checked={sel.mode !== "none"}
                        onChange={(e) => update(def.key, { mode: e.target.checked ? "all" : "none", scopes: [] })}
                      />
                      <div className="desc">
                        {def.description} <code>{def.key}</code>
                      </div>
                      <div>
                        {def.scope !== "GLOBAL" && sel.mode !== "none" && (
                          <>
                            <select
                              value={sel.mode}
                              onChange={(e) => update(def.key, { mode: e.target.value as Selection["mode"], scopes: sel.scopes })}
                            >
                              <option value="all">{def.scope === "TASK" ? "Alle Tasks" : "Alle Templates"}</option>
                              <option value="some">Nur ausgewählte</option>
                            </select>
                            {sel.mode === "some" && (
                              <div style={{ marginTop: 6 }}>
                                <span className="tags">
                                  {sel.scopes.map((scope) => (
                                    <button
                                      key={scope}
                                      className="tag yellow"
                                      style={{ background: "none", cursor: "pointer" }}
                                      onClick={() => update(def.key, { ...sel, scopes: sel.scopes.filter((s) => s !== scope) })}
                                      title="Entfernen"
                                    >
                                      {scope} ✕
                                    </button>
                                  ))}
                                </span>
                                <input
                                  list={`scopes-${def.key}`}
                                  placeholder="Name, Muster wie BedWars* oder #Kategorie"
                                  value={scopeInput[def.key] ?? ""}
                                  onChange={(e) => setScopeInput({ ...scopeInput, [def.key]: e.target.value })}
                                  onKeyDown={(e) => {
                                    const value = (scopeInput[def.key] ?? "").trim();
                                    if (e.key === "Enter" && value) {
                                      update(def.key, { ...sel, scopes: [...new Set([...sel.scopes, value])] });
                                      setScopeInput({ ...scopeInput, [def.key]: "" });
                                    }
                                  }}
                                  style={{ marginTop: 6 }}
                                />
                                <datalist id={`scopes-${def.key}`}>
                                  {options.map((o) => (
                                    <option key={o} value={o} />
                                  ))}
                                </datalist>
                              </div>
                            )}
                          </>
                        )}
                      </div>
                    </div>
                  );
                })}
            </div>
          ))
        )}
        <p className="muted small">
          Du kannst nur Rechte vergeben, die du selbst hast. <code>services.files</code> und Plugin-Rechte erlauben
          eigenen Code auf den Servern – vergib sie nur an Leute, denen du vertraust.
        </p>
        <div className="row">
          {role && !role.system && (
            <button className="btn danger" onClick={remove}>
              Löschen
            </button>
          )}
          <span className="spacer" />
          <button className="btn primary" onClick={save}>
            {role ? "Speichern" : "Rolle anlegen"}
          </button>
        </div>
      </div>
    </div>
  );
}
