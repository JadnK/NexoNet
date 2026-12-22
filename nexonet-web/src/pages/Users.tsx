import { useState } from "react";
import { api, ApiError, type Role, type Task, type User } from "../api";
import { useAuth } from "../auth";
import { relTime } from "../format";
import { Check, Field, Lamp, Modal, PageHeader, useFeedback, useLoad } from "../ui";

export default function Users() {
  const users = useLoad(() => api.get<User[]>("/api/users"));
  const roles = useLoad(() => api.get<Role[]>("/api/roles"));
  const tasks = useLoad(() => api.get<Task[]>("/api/tasks"));
  const { me } = useAuth();
  const { toast, fail, confirm } = useFeedback();
  const [editing, setEditing] = useState<User | "new" | null>(null);

  const run = async (action: () => Promise<unknown>, message: string) => {
    try {
      await action();
      toast(message);
      users.reload();
    } catch (e) {
      fail(e);
    }
  };

  return (
    <>
      <PageHeader
        title="Benutzer"
        sub="Wer ins Panel darf. Was jemand darf, legen die Rollen fest – auf Wunsch nur für bestimmte Tasks oder Kategorien."
        actions={
          <button className="btn primary" onClick={() => setEditing("new")}>
            Benutzer anlegen
          </button>
        }
      />
      <div className="table-wrap">
        <table className="table" data-mh="2 4 5 6">
          <thead>
            <tr>
              <th>Benutzer</th>
              <th>E-Mail</th>
              <th>Rollen</th>
              <th>Zugriff</th>
              <th>2FA</th>
              <th>Letzte Anmeldung</th>
              <th />
            </tr>
          </thead>
          <tbody>
            {(users.data ?? []).map((user) => (
              <tr key={user.id} style={user.disabled ? { opacity: 0.55 } : undefined}>
                <td>
                  <span className="name">{user.username}</span>
                  {user.id === me?.id && <span className="faint small"> (du)</span>}
                  {user.disabled && <div className="tag red">Deaktiviert</div>}
                </td>
                <td className="muted">{user.email || "Nicht hinterlegt"}</td>
                <td>
                  <span className="tags">
                    {user.roles.map((role) => (
                      <span className="tag" key={role.id}>
                        <span className="lamp" style={{ background: role.color, width: 8, height: 8 }} />
                        {role.name}
                      </span>
                    ))}
                    {user.roles.length === 0 && <span className="faint">keine</span>}
                  </span>
                </td>
                <td>
                  {(user.access ?? []).length === 0 ? (
                    <span className="faint">alles</span>
                  ) : (
                    <span className="tags">
                      {user.access.map((entry) => (
                        <span className="tag" key={entry}>
                          {entry.startsWith("#") ? `Kategorie ${entry.slice(1)}` : entry}
                        </span>
                      ))}
                    </span>
                  )}
                </td>
                <td>
                  <span className="state">
                    <Lamp color={user.totpEnabled ? "green" : "off"} />
                    {user.totpEnabled ? "aktiv" : "aus"}
                  </span>
                </td>
                <td className="muted">{relTime(user.lastLoginAt)}</td>
                <td className="actions">
                  <button className="btn ghost small" onClick={() => setEditing(user)}>
                    Bearbeiten
                  </button>
                  {!user.disabled && user.email && (
                    <button className="btn ghost small" onClick={async () => {
                      if (await confirm({ title: `Passwort-Link an ${user.username} senden?`,
                        text: "Der neue Link ersetzt vorherige Passwort-Links. Das aktuelle Passwort bleibt bis zur Verwendung gültig.",
                        confirm: "Link senden" }))
                        run(() => api.post(`/api/users/${user.id}/invitation`), `Passwort-Link an ${user.username} gesendet`);
                    }}>
                      Passwort-Link senden
                    </button>
                  )}
                  {user.totpEnabled && (
                    <button className="btn ghost small" onClick={() => run(() => api.post(`/api/users/${user.id}/reset-2fa`), `2FA von ${user.username} entfernt`)}>
                      2FA zurücksetzen
                    </button>
                  )}
                  <button className="btn ghost small" onClick={() => run(() => api.post(`/api/users/${user.id}/logout`), `${user.username} überall abgemeldet`)}>
                    Abmelden
                  </button>
                  {user.id !== me?.id && (
                    <button
                      className="btn ghost small"
                      onClick={async () => {
                        if (await confirm({ title: `${user.username} löschen?`, text: "Das Konto wird endgültig gelöscht. Das Protokoll bleibt erhalten.", confirm: "Löschen", danger: true }))
                          run(() => api.del(`/api/users/${user.id}`), `${user.username} gelöscht`);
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
      </div>
      {editing && (
        <UserDialog
          user={editing === "new" ? null : editing}
          roles={roles.data ?? []}
          tasks={tasks.data ?? []}
          self={editing !== "new" && editing.id === me?.id}
          onClose={() => setEditing(null)}
          onSaved={() => {
            setEditing(null);
            users.reload();
          }}
        />
      )}
    </>
  );
}

function UserDialog({
  user,
  roles,
  tasks,
  self,
  onClose,
  onSaved,
}: {
  user: User | null;
  roles: Role[];
  tasks: Task[];
  self: boolean;
  onClose: () => void;
  onSaved: () => void;
}) {
  const { me } = useAuth();
  const ownLimit = me?.access ?? [];
  const { toast, fail } = useFeedback();
  const [username, setUsername] = useState(user?.username ?? "");
  const [email, setEmail] = useState(user?.email ?? "");
  const [password, setPassword] = useState("");
  const [invite, setInvite] = useState(true);
  const [saving, setSaving] = useState(false);
  const [roleIds, setRoleIds] = useState<number[]>(user?.roles.map((r) => r.id) ?? []);
  const [disabled, setDisabled] = useState(user?.disabled ?? false);
  const [access, setAccess] = useState<string[]>(user?.access ?? ownLimit);
  const [limited, setLimited] = useState((user?.access ?? ownLimit).length > 0);
  const categories = [...new Set(tasks.map((t) => t.category ?? "").filter(Boolean))].sort((a, b) => a.localeCompare(b, "de"));
  const has = (entry: string) => access.some((a) => a.toLowerCase() === entry.toLowerCase());
  const toggle = (entry: string, on: boolean) =>
    setAccess(on ? [...access, entry] : access.filter((a) => a.toLowerCase() !== entry.toLowerCase()));
  const coveredByCategory = (task: Task) => !!task.category && has(`#${task.category}`);
  const others = access.filter((a) => !a.startsWith("#") && !tasks.some((t) => t.name.toLowerCase() === a.toLowerCase()));

  const save = async () => {
    if (saving) return;
    const limit = limited ? access : [];
    if (limited && limit.length === 0) {
      fail(new Error("Wähle mindestens eine Kategorie oder einen Task – oder gib Zugriff auf alles."));
      return;
    }
    if (!user && !invite && !password) {
      fail(new Error("Bitte ein Passwort festlegen oder die Einladung per E-Mail wählen."));
      return;
    }
    setSaving(true);
    try {
      if (user) {
        await api.put(`/api/users/${user.id}`, { email, roleIds, disabled, access: limit });
        if (password) await api.post(`/api/users/${user.id}/password`, { password });
        toast(`${user.username} gespeichert`);
      } else {
        await api.post("/api/users", { username, email, password: invite ? "" : password, roleIds, access: limit });
        toast(invite ? `${username} angelegt und Einladungs-E-Mail gesendet` : `${username} angelegt`);
      }
      onSaved();
    } catch (e) {
      fail(e);
      if (e instanceof ApiError && e.data.userCreated === true) onSaved();
    } finally {
      setSaving(false);
    }
  };

  return (
    <Modal
      title={user ? user.username : "Benutzer anlegen"}
      onClose={onClose}
      footer={
        <>
          <button className="btn ghost" onClick={onClose}>
            Abbrechen
          </button>
          <button className="btn primary" onClick={save} disabled={saving}>
            {user ? "Speichern" : "Anlegen"}
          </button>
        </>
      }
    >
      {!user && (
        <Field label="Benutzername">
          <input value={username} onChange={(e) => setUsername(e.target.value)} autoComplete="off" />
        </Field>
      )}
      <Field label="E-Mail-Adresse" hint={user ? "Für Passwort-Wiederherstellung und ausgewählte Benachrichtigungen." : "Für dieses Konto erforderlich."}>
        <input type="email" value={email} onChange={(e) => setEmail(e.target.value)} autoComplete="email" />
      </Field>
      {!user && <Check checked={invite} onChange={setInvite} label="Einladungslink per E-Mail senden"
        hint="Der Benutzer legt sein Passwort selbst fest. Erfordert den E-Mail-Dienst und eine öffentliche HTTPS-Panel-Adresse. Der Link ist 24 Stunden gültig." />}
      {(user || !invite) && <Field label={user ? "Neues Passwort" : "Passwort"} hint={user ? "Leer lassen, um es nicht zu ändern. Ändern meldet den Benutzer überall ab." : "Mindestens 10 Zeichen"}>
        <input type="password" value={password} onChange={(e) => setPassword(e.target.value)} autoComplete="new-password" />
      </Field>}
      <div className="field">
        <span className="label">Rollen</span>
        {roles.map((role) => (
          <Check
            key={role.id}
            checked={roleIds.includes(role.id)}
            onChange={(on) => setRoleIds(on ? [...roleIds, role.id] : roleIds.filter((id) => id !== role.id))}
            label={role.name}
            hint={role.description}
          />
        ))}
        <span className="hint">Du kannst nur Rollen vergeben, deren Rechte du selbst hast.</span>
      </div>
      <div className="field">
        <span className="label">Zugriff</span>
        {ownLimit.length === 0 && (
          <Check checked={!limited} onChange={(on) => setLimited(!on)} label="Alle Tasks und Templates" hint="Was die Rollen erlauben, gilt überall." />
        )}
        <Check
          checked={limited}
          onChange={(on) => setLimited(ownLimit.length > 0 || on)}
          label="Nur bestimmte Kategorien und Tasks"
          hint="Die Rechte der Rollen gelten dann nur hier. Alles andere sieht der Benutzer nicht."
        />
        {limited && (
          <div style={{ marginLeft: 26, marginTop: 4 }}>
            {categories.map((c) => (
              <Check key={c} checked={has(`#${c}`)} onChange={(on) => toggle(`#${c}`, on)} label={`Kategorie ${c}`} hint="Auch Tasks, die später in diese Kategorie kommen." />
            ))}
            {tasks.map((t) => (
              <Check
                key={t.name}
                checked={has(t.name) || coveredByCategory(t)}
                disabled={coveredByCategory(t)}
                onChange={(on) => toggle(t.name, on)}
                label={t.name}
                hint={t.category ? `Kategorie ${t.category}` : "Netzwerk"}
              />
            ))}
            {others.map((entry) => (
              <Check key={entry} checked onChange={() => toggle(entry, false)} label={entry} hint="Muster oder Task, den es nicht mehr gibt" />
            ))}
          </div>
        )}
      </div>
      {user && !self && <Check checked={disabled} onChange={setDisabled} label="Konto deaktivieren" hint="Meldet sofort überall ab." />}
    </Modal>
  );
}
