import { useState, type FormEvent } from "react";
import { api, type Me } from "../api";
import { useAuth } from "../auth";
import { Check, Field, Notice, SignalMark } from "../ui";

/** First start: setup code from the console, admin account, network basics. */
export default function Setup() {
  const { setMe, refresh } = useAuth();
  const [step, setStep] = useState(0);
  const [token, setToken] = useState("");
  const [username, setUsername] = useState("");
  const [email, setEmail] = useState("");
  const [password, setPassword] = useState("");
  const [repeat, setRepeat] = useState("");
  const [networkName, setNetworkName] = useState("");
  const [proxy, setProxy] = useState("VELOCITY");
  const [eula, setEula] = useState(false);
  const [starter, setStarter] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const next = (e: FormEvent) => {
    e.preventDefault();
    setError(null);
    if (step === 1) {
      if (password.length < 10) return setError("Das Passwort muss mindestens 10 Zeichen lang sein.");
      if (password !== repeat) return setError("Die Passwörter stimmen nicht überein.");
    }
    setStep(step + 1);
  };

  const finish = async (e: FormEvent) => {
    e.preventDefault();
    setBusy(true);
    setError(null);
    try {
      const me = await api.post<Me>("/api/setup", { token, username, email, password, networkName, proxy, eula, starter });
      await refresh();
      setMe(me);
      window.history.replaceState(null, "", "/");
    } catch (err) {
      setError(err instanceof Error ? err.message : String(err));
      if (err instanceof Error && err.message.includes("Setup-Code")) setStep(0);
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="auth">
      <div className="auth-card wide">
        <div className="auth-head">
          <SignalMark size={40} />
          <div>
            <h1>NexoNet einrichten</h1>
            <div className="muted">Drei Schritte, dann läuft dein Netzwerk.</div>
          </div>
        </div>
        <div className="steps" aria-hidden="true">
          {[0, 1, 2].map((i) => (
            <span key={i} className={i <= step ? "done" : ""} />
          ))}
        </div>
        <div className="panel">
          <div className="panel-body">
            {error && <Notice kind="error">{error}</Notice>}
            {step === 0 && (
              <form onSubmit={next}>
                <h2>Setup-Code</h2>
                <p className="muted">
                  Der Code steht in der Konsole beim Start von NexoNet und in der Datei <code>setup-token.txt</code> im
                  NexoNet-Ordner. Er stellt sicher, dass nur du das erste Admin-Konto anlegst.
                </p>
                <Field label="Code">
                  <input
                    value={token}
                    onChange={(e) => setToken(e.target.value.toUpperCase())}
                    placeholder="XXXX-XXXX-XXXX"
                    autoFocus
                    required
                    style={{ fontFamily: "var(--mono)", letterSpacing: "0.12em" }}
                  />
                </Field>
                <button className="btn primary" type="submit">
                  Weiter
                </button>
              </form>
            )}
            {step === 1 && (
              <form onSubmit={next}>
                <h2>Admin-Konto</h2>
                <p className="muted">Dieses Konto hat alle Rechte. Weitere Benutzer mit eingeschränkten Rechten legst du später an.</p>
                <Field label="Benutzername" hint="3–32 Zeichen: Buchstaben, Zahlen, Punkt, Unterstrich, Bindestrich">
                  <input value={username} onChange={(e) => setUsername(e.target.value)} autoComplete="username" autoFocus required />
                </Field>
                <Field label="E-Mail-Adresse">
                  <input type="email" value={email} onChange={(e) => setEmail(e.target.value)} autoComplete="email" required />
                </Field>
                <div className="grid-2">
                  <Field label="Passwort" hint="Mindestens 10 Zeichen">
                    <input type="password" value={password} onChange={(e) => setPassword(e.target.value)} autoComplete="new-password" required />
                  </Field>
                  <Field label="Passwort wiederholen">
                    <input type="password" value={repeat} onChange={(e) => setRepeat(e.target.value)} autoComplete="new-password" required />
                  </Field>
                </div>
                <div className="row">
                  <button type="button" className="btn ghost" onClick={() => setStep(0)}>
                    Zurück
                  </button>
                  <button className="btn primary" type="submit">
                    Weiter
                  </button>
                </div>
              </form>
            )}
            {step === 2 && (
              <form onSubmit={finish}>
                <h2>Netzwerk</h2>
                <Field label="Name des Netzwerks" hint="Erscheint im Panel und in Proxy-Nachrichten.">
                  <input value={networkName} onChange={(e) => setNetworkName(e.target.value)} placeholder="Mein Netzwerk" autoFocus />
                </Field>
                <Field label="Proxy" hint="Velocity ist schneller und sicherer (signierte Spielerdaten). BungeeCord nur, wenn du es brauchst.">
                  <select value={proxy} onChange={(e) => setProxy(e.target.value)}>
                    <option value="VELOCITY">Velocity (empfohlen)</option>
                    <option value="BUNGEECORD">BungeeCord</option>
                  </select>
                </Field>
                <Check
                  checked={starter}
                  onChange={setStarter}
                  label="Start-Netzwerk anlegen"
                  hint="Legt einen Proxy und eine Lobby mit den neuesten Versionen an, die sofort starten."
                />
                <Check
                  checked={eula}
                  onChange={setEula}
                  label={
                    <>
                      Ich akzeptiere die{" "}
                      <a href="https://aka.ms/MinecraftEULA" target="_blank" rel="noreferrer">
                        Minecraft-EULA
                      </a>
                    </>
                  }
                  hint="Ohne Zustimmung starten nur Proxies. Du kannst das später in den Einstellungen nachholen."
                />
                <div className="row">
                  <button type="button" className="btn ghost" onClick={() => setStep(1)}>
                    Zurück
                  </button>
                  <button className="btn primary" type="submit" disabled={busy}>
                    {busy ? "Richte ein …" : "Einrichtung abschließen"}
                  </button>
                </div>
              </form>
            )}
          </div>
        </div>
      </div>
    </div>
  );
}
