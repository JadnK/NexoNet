import { useEffect, useState, type FormEvent } from "react";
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
  const [importing, setImporting] = useState(false);
  const [importFile, setImportFile] = useState<File | null>(null);
  const [progress, setProgress] = useState<number | null>(null);
  const [restarting, setRestarting] = useState<string | null>(null);

  // a failed import from the last start shows up here
  useEffect(() => {
    api
      .get<{ available: boolean; failed: string }>("/api/setup/import")
      .then((info) => info.failed && setError(`Der letzte Import wurde nicht übernommen: ${info.failed}`))
      .catch(() => undefined);
  }, []);

  const startImport = async (e: FormEvent) => {
    e.preventDefault();
    if (!importFile) return;
    setError(null);
    setBusy(true);
    setProgress(0);
    try {
      const result = await uploadExport(importFile, token, (loaded, total) => setProgress(total ? loaded / total : null));
      setRestarting(`Export von NexoNet ${result.version} geprüft. NexoNet startet neu und übernimmt ihn …`);
      await waitForRestart();
      window.location.replace("/");
    } catch (err) {
      setError(err instanceof Error ? err.message : String(err));
      setProgress(null);
    } finally {
      setBusy(false);
    }
  };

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
            {restarting && <Notice>{restarting}</Notice>}
            {importing && !restarting && (
              <form onSubmit={startImport}>
                <h2>Aus einem Export wiederherstellen</h2>
                <p className="muted">
                  Übernimmt ein komplettes NexoNet aus <strong>Backups → Vollständiger Export</strong>: Benutzer, Rollen, Tasks,
                  Einstellungen, Templates und die Dateien aller Server. Das geht nur jetzt, solange es hier noch kein Konto
                  gibt. Daten von Worker-Nodes werden zugestellt, sobald sie sich mit dieser Head-Node verbinden.
                </p>
                <Field label="Setup-Code" hint="Steht in der Konsole und in setup-token.txt.">
                  <input
                    value={token}
                    onChange={(e) => setToken(e.target.value.toUpperCase())}
                    placeholder="XXXX-XXXX-XXXX"
                    required
                    style={{ fontFamily: "var(--mono)", letterSpacing: "0.12em" }}
                  />
                </Field>
                <Field label="Export-Datei (.zip)">
                  <input type="file" accept=".zip,application/zip" onChange={(e) => setImportFile(e.target.files?.[0] ?? null)} required />
                </Field>
                {progress !== null && (
                  <div className="muted small" style={{ marginBottom: 12 }}>
                    {progress < 1 ? `Wird hochgeladen … ${Math.round(progress * 100)} %` : "Wird geprüft …"}
                  </div>
                )}
                <div className="row">
                  <button type="button" className="btn ghost" disabled={busy} onClick={() => setImporting(false)}>
                    Zurück
                  </button>
                  <button className="btn primary" type="submit" disabled={busy || !importFile}>
                    Prüfen und übernehmen
                  </button>
                </div>
              </form>
            )}
            {!importing && step === 0 && (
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
                <div className="row">
                  <button className="btn primary" type="submit">
                    Weiter
                  </button>
                  <button type="button" className="btn ghost" onClick={() => setImporting(true)}>
                    Aus einem Export wiederherstellen
                  </button>
                </div>
              </form>
            )}
            {!importing && step === 1 && (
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
            {!importing && step === 2 && (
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

/** Sends the export as it is (no form): it can be many gigabytes, the server reads it as a stream. */
function uploadExport(
  file: File,
  token: string,
  onProgress: (loaded: number, total: number) => void,
): Promise<{ version: string; head: string }> {
  return new Promise((resolve, reject) => {
    const xhr = new XMLHttpRequest();
    xhr.open("POST", "/api/setup/import");
    xhr.setRequestHeader("X-Requested-With", "nexonet");
    xhr.setRequestHeader("X-Setup-Token", token);
    xhr.setRequestHeader("Content-Type", "application/zip");
    xhr.upload.onprogress = (e) => onProgress(e.loaded, e.lengthComputable ? e.total : 0);
    xhr.onerror = () => reject(new Error("Verbindung zum Panel unterbrochen"));
    xhr.onload = () => {
      let data: Record<string, unknown> = {};
      try {
        data = JSON.parse(xhr.responseText || "{}");
      } catch {
        // plain text answer
      }
      if (xhr.status >= 200 && xhr.status < 300) {
        resolve(data as { version: string; head: string });
      } else {
        reject(new Error((data.error as string) || xhr.responseText || `Fehler ${xhr.status}`));
      }
    };
    xhr.send(file);
  });
}

/** Waits until NexoNet answers again after the restart that applies the import. */
async function waitForRestart() {
  await new Promise((r) => setTimeout(r, 4000));
  for (let i = 0; i < 300; i++) {
    try {
      const status = await api.get<{ setupRequired: boolean }>("/api/auth/status");
      if (!status.setupRequired) return;
      const info = await api.get<{ failed: string }>("/api/setup/import");
      if (info.failed) throw new Error(`Der Import wurde nicht übernommen: ${info.failed}`);
    } catch (err) {
      if (err instanceof Error && err.message.startsWith("Der Import")) throw err;
      // still restarting
    }
    await new Promise((r) => setTimeout(r, 2000));
  }
  throw new Error("NexoNet meldet sich nicht zurück – Konsole der Node prüfen");
}
