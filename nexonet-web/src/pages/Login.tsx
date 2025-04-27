import { useState, type FormEvent } from "react";
import { api, ApiError, type Me } from "../api";
import { useAuth } from "../auth";
import { Field, Notice, SignalMark } from "../ui";

export default function Login() {
  const { status, setMe } = useAuth();
  const [username, setUsername] = useState("");
  const [password, setPassword] = useState("");
  const [code, setCode] = useState("");
  const [needCode, setNeedCode] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    setBusy(true);
    setError(null);
    try {
      const me = await api.post<Me>("/api/auth/login", { username, password, code: needCode ? code : undefined });
      setMe(me);
    } catch (err) {
      if (err instanceof ApiError && err.data.totpRequired) {
        if (needCode) setError(err.message);
        setNeedCode(true);
      } else {
        setError(err instanceof Error ? err.message : String(err));
      }
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="auth">
      <div className="auth-card">
        <div className="auth-head">
          <SignalMark size={40} />
          <div>
            <h1>{status?.networkName ?? "NexoNet"}</h1>
            <div className="muted">NexoNet {status?.version}</div>
          </div>
        </div>
        <div className="panel">
          <div className="panel-body">
            <form onSubmit={submit}>
              {error && <Notice kind="error">{error}</Notice>}
              {!needCode ? (
                <>
                  <Field label="Benutzername">
                    <input autoComplete="username" value={username} onChange={(e) => setUsername(e.target.value)} autoFocus required />
                  </Field>
                  <Field label="Passwort">
                    <input type="password" autoComplete="current-password" value={password} onChange={(e) => setPassword(e.target.value)} required />
                  </Field>
                </>
              ) : (
                <Field label="Code aus der Authenticator-App" hint="Sechs Ziffern, ändert sich alle 30 Sekunden.">
                  <input
                    inputMode="numeric"
                    autoComplete="one-time-code"
                    maxLength={7}
                    value={code}
                    onChange={(e) => setCode(e.target.value)}
                    autoFocus
                    style={{ fontFamily: "var(--mono)", letterSpacing: "0.2em", fontSize: "1.2rem" }}
                  />
                </Field>
              )}
              <button className="btn primary" disabled={busy} type="submit">
                {needCode ? "Bestätigen" : "Anmelden"}
              </button>
              {needCode && (
                <button type="button" className="btn ghost" onClick={() => { setNeedCode(false); setCode(""); }}>
                  Zurück
                </button>
              )}
            </form>
          </div>
        </div>
        <p className="muted small" style={{ marginTop: 14 }}>
          Passwort vergessen? Auf der Konsole der Head-Node <span className="kbd">reset-password name</span> eingeben.
        </p>
      </div>
    </div>
  );
}
