import { useEffect, useState } from "react";
import QRCode from "qrcode";
import { api } from "../api";
import { useAuth } from "../auth";
import { relTime } from "../format";
import CodeInput, { codeDigits } from "../components/CodeInput";
import { CopyField, Field, Modal, Notice, PageHeader, useFeedback, useLoad } from "../ui";

interface SessionRow {
  id: string;
  createdAt: number;
  lastSeenAt: number;
  ip?: string;
  userAgent?: string;
  current: boolean;
}

interface TokenRow {
  id: number;
  name: string;
  prefix: string;
  createdAt: number;
  expiresAt?: number | null;
  lastUsedAt?: number | null;
}

export default function Account() {
  const { me, refresh } = useAuth();
  const { toast, fail } = useFeedback();
  const sessions = useLoad(() => api.get<SessionRow[]>("/api/account/sessions"));
  const tokens = useLoad(() => api.get<TokenRow[]>("/api/account/tokens"));
  const trusted = useLoad(() => api.get<{ count: number }>("/api/account/trusted-devices"));
  const [current, setCurrent] = useState("");
  const [password, setPassword] = useState("");
  const [totp, setTotp] = useState<{ secret: string; uri: string; qr: string } | null>(null);
  const [code, setCode] = useState("");
  const [disablePassword, setDisablePassword] = useState("");
  const [tokenName, setTokenName] = useState("");
  const [tokenDays, setTokenDays] = useState("90");
  const [newToken, setNewToken] = useState<string | null>(null);

  useEffect(() => {
    if (totp && !totp.qr) {
      QRCode.toDataURL(totp.uri, { margin: 1, width: 200, color: { dark: "#1f2426", light: "#e3e7e0" } }).then((qr) => setTotp({ ...totp, qr }));
    }
  }, [totp]);

  if (!me) return null;

  return (
    <>
      <PageHeader title="Konto" sub={`Angemeldet als ${me.username}`} />
      {me.require2fa && <Notice>In diesem Netzwerk ist Zwei-Faktor-Anmeldung Pflicht. Richte sie ein, um weiterzumachen.</Notice>}

      <div className="form-block">
        <div className="explain">
          <h2>Zwei-Faktor-Anmeldung</h2>
          <p>Mit einer App wie Aegis, Google Authenticator oder 1Password.</p>
        </div>
        <div className="fields">
          {me.totpEnabled ? (
            <>
              <p>Aktiv. Beim Login fragt NexoNet nach dem Code aus deiner App.</p>
              {(trusted.data?.count ?? 0) > 0 && (
                <div className="row">
                  <span className="muted">
                    {trusted.data!.count === 1
                      ? "1 Browser ist gemerkt und braucht keinen Code."
                      : `${trusted.data!.count} Browser sind gemerkt und brauchen keinen Code.`}
                  </span>
                  <button
                    className="btn ghost small"
                    onClick={async () => {
                      try {
                        await api.del("/api/account/trusted-devices");
                        toast("Gemerkte Browser vergessen – dort wird wieder nach dem Code gefragt");
                        trusted.reload();
                      } catch (e) {
                        fail(e);
                      }
                    }}
                  >
                    Alle vergessen
                  </button>
                </div>
              )}
              <div className="row">
                <input type="password" placeholder="Passwort zum Ausschalten" value={disablePassword} onChange={(e) => setDisablePassword(e.target.value)} style={{ maxWidth: 260 }} />
                <button
                  className="btn danger"
                  onClick={async () => {
                    try {
                      await api.post("/api/account/totp/disable", { password: disablePassword });
                      toast("Zwei-Faktor-Anmeldung ausgeschaltet");
                      setDisablePassword("");
                      refresh();
                    } catch (e) {
                      fail(e);
                    }
                  }}
                >
                  Ausschalten
                </button>
              </div>
            </>
          ) : (
            <div>
              <button
                className="btn primary"
                onClick={async () => {
                  try {
                    const result = await api.post<{ secret: string; uri: string }>("/api/account/totp/setup");
                    setTotp({ ...result, qr: "" });
                    setCode("");
                  } catch (e) {
                    fail(e);
                  }
                }}
              >
                Einrichten
              </button>
            </div>
          )}
        </div>
      </div>

      <div className="form-block">
        <div className="explain">
          <h2>Passwort</h2>
          <p>Ändern meldet dich auf allen anderen Geräten ab.</p>
        </div>
        <div className="fields">
          <div className="grid-2">
            <Field label="Aktuelles Passwort">
              <input type="password" value={current} onChange={(e) => setCurrent(e.target.value)} autoComplete="current-password" />
            </Field>
            <Field label="Neues Passwort" hint="Mindestens 10 Zeichen">
              <input type="password" value={password} onChange={(e) => setPassword(e.target.value)} autoComplete="new-password" />
            </Field>
          </div>
          <div>
            <button
              className="btn"
              onClick={async () => {
                try {
                  await api.post("/api/account/password", { current, password });
                  toast("Passwort geändert");
                  setCurrent("");
                  setPassword("");
                  sessions.reload();
                } catch (e) {
                  fail(e);
                }
              }}
            >
              Passwort ändern
            </button>
          </div>
        </div>
      </div>

      <div className="form-block">
        <div className="explain">
          <h2>Angemeldete Geräte</h2>
        </div>
        <div className="fields">
          <div className="table-wrap">
            <table className="table">
              <tbody>
                {(sessions.data ?? []).map((s) => (
                  <tr key={s.id}>
                    <td>
                      <div>{s.userAgent?.replace(/\(.*?\)/g, "").slice(0, 60) ?? "Unbekannt"}</div>
                      <div className="faint small">
                        {s.ip} · zuletzt {relTime(s.lastSeenAt)}
                      </div>
                    </td>
                    <td className="actions">
                      {s.current ? (
                        <span className="tag green">Dieses Gerät</span>
                      ) : (
                        <button
                          className="btn ghost small"
                          onClick={async () => {
                            await api.del(`/api/account/sessions/${s.id}`).catch(fail);
                            sessions.reload();
                          }}
                        >
                          Abmelden
                        </button>
                      )}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </div>
      </div>

      <div className="form-block">
        <div className="explain">
          <h2>API-Tokens</h2>
          <p>
            Für Skripte und Automatisierung: <code>Authorization: Bearer nxt_…</code>. Ein Token hat dieselben Rechte wie du.
          </p>
        </div>
        <div className="fields">
          <div className="row">
            <input placeholder="Name, z. B. Discord-Bot" value={tokenName} onChange={(e) => setTokenName(e.target.value)} style={{ maxWidth: 260 }} />
            <select value={tokenDays} onChange={(e) => setTokenDays(e.target.value)} style={{ maxWidth: 160 }}>
              <option value="30">30 Tage</option>
              <option value="90">90 Tage</option>
              <option value="365">1 Jahr</option>
              <option value="0">Unbegrenzt</option>
            </select>
            <button
              className="btn"
              onClick={async () => {
                try {
                  const result = await api.post<{ secret: string }>("/api/account/tokens", { name: tokenName, days: Number(tokenDays) || null });
                  setNewToken(result.secret);
                  setTokenName("");
                  tokens.reload();
                } catch (e) {
                  fail(e);
                }
              }}
            >
              Token erstellen
            </button>
          </div>
          {newToken && (
            <Notice>
              <p style={{ marginBottom: 8 }}>Kopiere das Token jetzt – es wird nur einmal angezeigt.</p>
              <CopyField value={newToken} />
            </Notice>
          )}
          {(tokens.data ?? []).length > 0 && (
            <div className="table-wrap">
              <table className="table">
                <tbody>
                  {(tokens.data ?? []).map((t) => (
                    <tr key={t.id}>
                      <td>
                        <strong>{t.name}</strong> <span className="mono small faint">{t.prefix}…</span>
                        <div className="faint small">
                          zuletzt genutzt {relTime(t.lastUsedAt)}
                          {t.expiresAt ? ` · läuft ab ${relTime(t.expiresAt).replace("vor ", "")}` : " · läuft nicht ab"}
                        </div>
                      </td>
                      <td className="actions">
                        <button
                          className="btn ghost small"
                          onClick={async () => {
                            await api.del(`/api/account/tokens/${t.id}`).catch(fail);
                            tokens.reload();
                          }}
                        >
                          Widerrufen
                        </button>
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
        </div>
      </div>

      {totp && (
        <Modal
          title="Zwei-Faktor-Anmeldung einrichten"
          onClose={() => setTotp(null)}
          footer={
            <>
              <button className="btn ghost" onClick={() => setTotp(null)}>
                Abbrechen
              </button>
              <button
                className="btn primary"
                onClick={async () => {
                  try {
                    await api.post("/api/account/totp/enable", { secret: totp.secret, code: codeDigits(code) });
                    toast("Zwei-Faktor-Anmeldung ist aktiv");
                    setTotp(null);
                    refresh();
                  } catch (e) {
                    fail(e);
                  }
                }}
              >
                Aktivieren
              </button>
            </>
          }
        >
          <p>Scanne den Code mit deiner Authenticator-App und gib danach die sechs Ziffern ein.</p>
          {totp.qr && <img src={totp.qr} alt="QR-Code für die Authenticator-App" width={200} height={200} style={{ borderRadius: 4 }} />}
          <Field label="Oder den Schlüssel von Hand eingeben">
            <CopyField value={totp.secret} />
          </Field>
          <Field label="Code aus der App">
            <CodeInput value={code} onChange={setCode} />
          </Field>
        </Modal>
      )}
    </>
  );
}
