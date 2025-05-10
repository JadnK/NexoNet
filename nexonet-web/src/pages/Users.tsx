import { useState } from "react";
import { api, type Role, type User } from "../api";
import { useAuth } from "../auth";
import { relTime } from "../format";
import { Check, Field, Lamp, Modal, PageHeader, useFeedback, useLoad } from "../ui";

export default function Users() {
  const users = useLoad(() => api.get<User[]>("/api/users"));
  const roles = useLoad(() => api.get<Role[]>("/api/roles"));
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
        sub="Wer ins Panel darf. Was jemand darf, legen die Rollen fest."
        actions={
          <button className="btn primary" onClick={() => setEditing("new")}>
            Benutzer anlegen
          </button>
        }
      />
      <div className="table-wrap">
        <table className="table">
          <thead>
            <tr>
              <th>Benutzer</th>
              <th>Rollen</th>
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

function UserDialog({ user, roles, self, onClose, onSaved }: { user: User | null; roles: Role[]; self: boolean; onClose: () => void; onSaved: () => void }) {
  const { toast, fail } = useFeedback();
  const [username, setUsername] = useState(user?.username ?? "");
  const [password, setPassword] = useState("");
  const [roleIds, setRoleIds] = useState<number[]>(user?.roles.map((r) => r.id) ?? []);
  const [disabled, setDisabled] = useState(user?.disabled ?? false);

  const save = async () => {
    try {
      if (user) {
        await api.put(`/api/users/${user.id}`, { roleIds, disabled });
        if (password) await api.post(`/api/users/${user.id}/password`, { password });
        toast(`${user.username} gespeichert`);
      } else {
        await api.post("/api/users", { username, password, roleIds });
        toast(`${username} angelegt`);
      }
      onSaved();
    } catch (e) {
      fail(e);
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
          <button className="btn primary" onClick={save}>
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
      <Field label={user ? "Neues Passwort" : "Passwort"} hint={user ? "Leer lassen, um es nicht zu ändern. Ändern meldet den Benutzer überall ab." : "Mindestens 10 Zeichen"}>
        <input type="password" value={password} onChange={(e) => setPassword(e.target.value)} autoComplete="new-password" />
      </Field>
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
      {user && !self && <Check checked={disabled} onChange={setDisabled} label="Konto deaktivieren" hint="Meldet sofort überall ab." />}
    </Modal>
  );
}
