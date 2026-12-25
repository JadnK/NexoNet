import { useEffect, useState, type FormEvent } from "react";
import { useNavigate } from "react-router-dom";
import { api, ApiError, type Me } from "../api";
import { useAuth } from "../auth";
import CodeInput, { codeDigits } from "../components/CodeInput";
import { Check, Field, Notice, SignalMark } from "../ui";

export default function Login() {
  const { status, setMe, refresh } = useAuth();
  const navigate = useNavigate();
  const [username, setUsername] = useState("");
  const [password, setPassword] = useState("");
  const [code, setCode] = useState("");
  const [needCode, setNeedCode] = useState(false);
  const [remember, setRemember] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [resetToken] = useState(() => new URLSearchParams(window.location.hash.slice(1)).get("reset") ?? "");
  const [mode, setMode] = useState<"login" | "forgot" | "reset">(resetToken ? "reset" : "login");
  const [email, setEmail] = useState("");
  const [message, setMessage] = useState("");
  const [repeat, setRepeat] = useState("");

  useEffect(() => {
    if (resetToken) window.history.replaceState(null, "", window.location.pathname + window.location.search);
  }, [resetToken]);

  const submit = async (e?: FormEvent, typedCode?: string) => {
    e?.preventDefault();
    if (busy) return;
    setBusy(true);
    setError(null);
    try {
      if (mode === "forgot") {
        await api.post("/api/auth/forgot-password", { email });
        setMessage("Falls ein aktives Konto mit dieser Adresse existiert, wurde eine E-Mail versendet.");
        return;
      }
      if (mode === "reset") {
        if (password !== repeat) throw new Error("Die Passwörter stimmen nicht überein.");
        await api.post("/api/auth/reset-password", { token: resetToken, password });
        await refresh();
        navigate("/", { replace: true });
        setMessage("Das Passwort wurde geändert. Du kannst dich jetzt anmelden.");
        setMode("login");
        setPassword("");
        setRepeat("");
        return;
      }
      const me = await api.post<Me>("/api/auth/login", {
        username,
        password,
        code: needCode ? codeDigits(typedCode ?? code) : undefined,
        remember: needCode && remember,
      });
      setMe(me);
    } catch (err) {
      if (err instanceof ApiError && err.data.totpRequired) {
        if (needCode) {
          setError(err.message);
          setCode("");
        }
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
              {message && <Notice>{message}</Notice>}
              {mode === "forgot" ? (
                <Field label="E-Mail-Adresse">
                  <input type="email" autoComplete="email" value={email} onChange={(e) => setEmail(e.target.value)} autoFocus required />
                </Field>
              ) : mode === "reset" ? (
                <>
                  <Field label="Neues Passwort" hint="Mindestens 10 Zeichen">
                    <input type="password" autoComplete="new-password" value={password} onChange={(e) => setPassword(e.target.value)} autoFocus required />
                  </Field>
                  <Field label="Passwort wiederholen">
                    <input type="password" autoComplete="new-password" value={repeat} onChange={(e) => setRepeat(e.target.value)} required />
                  </Field>
                </>
              ) : !needCode ? (
                <>
                  <Field label="Benutzername">
                    <input autoComplete="username" value={username} onChange={(e) => setUsername(e.target.value)} autoFocus required />
                  </Field>
                  <Field label="Passwort">
                    <input type="password" autoComplete="current-password" value={password} onChange={(e) => setPassword(e.target.value)} required />
                  </Field>
                </>
              ) : (
                <>
                  <Field label="Code aus der Authenticator-App" hint="Sechs Ziffern, ändert sich alle 30 Sekunden.">
                    <CodeInput value={code} onChange={setCode} onComplete={(full) => submit(undefined, full)} autoFocus disabled={busy} />
                  </Field>
                  <Check
                    checked={remember}
                    onChange={setRemember}
                    label="Diesen Browser 30 Tage merken"
                    hint="Dann fragt NexoNet hier nur noch nach dem Passwort. Nicht auf fremden Geräten."
                  />
                </>
              )}
              <button className="btn primary" disabled={busy} type="submit">
                {mode === "forgot" ? "Link anfordern" : mode === "reset" ? "Passwort festlegen" : needCode ? "Bestätigen" : "Anmelden"}
              </button>
              {mode !== "login" && (
                <button type="button" className="btn ghost" onClick={() => { setMode("login"); setError(null); setMessage(""); if (resetToken) navigate("/", { replace: true }); }}>
                  Zurück zur Anmeldung
                </button>
              )}
              {mode === "login" && needCode && (
                <button type="button" className="btn ghost" onClick={() => { setNeedCode(false); setCode(""); }}>
                  Zurück
                </button>
              )}
            </form>
          </div>
        </div>
        {mode === "login" && <p className="muted small" style={{ marginTop: 14 }}>
          {status?.passwordResetAvailable && <button type="button" className="btn ghost small" onClick={() => { setMode("forgot"); setError(null); setMessage(""); }}>Passwort vergessen?</button>}
          Alternativ auf der Konsole der Head-Node <span className="kbd">reset-password name</span> eingeben.
        </p>}
      </div>
    </div>
  );
}
