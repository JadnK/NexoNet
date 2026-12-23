import { useEffect, useState } from "react";
import { api, type UpdateInfo } from "../api";
import { useCan } from "../auth";
import { Bar, Modal, Notice, useFeedback } from "../ui";

const DISMISS_KEY = "nexonet.update.dismissed";
/** Dispatch on window to open the dialog from elsewhere (settings page). */
export const OPEN_UPDATE_EVENT = "nexonet:update";

type Phase = "ask" | "installing" | "restarting" | "done" | "failed";

function dismissedFor(version: string) {
  try {
    return localStorage.getItem(DISMISS_KEY) === version;
  } catch {
    return false;
  }
}

function dismiss(version: string) {
  try {
    localStorage.setItem(DISMISS_KEY, version);
  } catch {
    /* private mode – the dialog just shows again next time */
  }
}

/** Renders the release notes (headings and bullet points of the changelog). */
export function ReleaseNotes({ text }: { text: string }) {
  // The release workflow appends an "Installation" section with shell commands – not needed here.
  const notes = text.split(/^#{1,4}\s*Installation\s*$/m)[0];
  const lines = notes.split(/\r?\n/).filter((line) => line.trim() && !line.startsWith("```"));
  return (
    <div className="release-notes">
      {lines.map((line, i) => {
        const clean = line.replace(/`([^`]+)`/g, "$1").replace(/\*\*([^*]+)\*\*/g, "$1");
        if (/^#{1,4}\s/.test(clean)) return <h3 key={i}>{clean.replace(/^#+\s*/, "")}</h3>;
        if (/^\s*[-*]\s/.test(clean)) return <p key={i} className="bullet">{clean.replace(/^\s*[-*]\s/, "")}</p>;
        return <p key={i}>{clean}</p>;
      })}
    </div>
  );
}

/**
 * Asks admins to install a new NexoNet release as soon as one is available, then follows the
 * download and restart and reloads the panel on the new version.
 */
/** An update that already runs (the panel was reloaded or re-rendered meanwhile) is followed, not offered again. */
function phaseOf(info: UpdateInfo): Phase | null {
  if (info.state === "DOWNLOADING") return "installing";
  if (info.state === "RESTARTING") return "restarting";
  return null;
}

export default function UpdateDialog() {
  const { can } = useCan();
  const allowed = can("settings.manage");
  const { fail } = useFeedback();
  const [info, setInfo] = useState<UpdateInfo | null>(null);
  const [open, setOpen] = useState(false);
  const [phase, setPhase] = useState<Phase>("ask");

  useEffect(() => {
    if (!allowed) return;
    const load = async () => {
      try {
        let current = await api.get<UpdateInfo>("/api/system/update");
        if (current.checkedAt == null && current.autoCheck) {
          current = await api.post<UpdateInfo>("/api/system/update/check");
        }
        setInfo(current);
        const running = phaseOf(current);
        if (running) {
          setPhase(running);
          setOpen(true);
        } else if (current.available && current.latest && !dismissedFor(current.latest)) {
          setPhase((phase) => (phase === "installing" || phase === "restarting" || phase === "done" ? phase : "ask"));
          setOpen(true);
        }
      } catch {
        /* no update info – nothing to ask */
      }
    };
    const openFromSettings = () => {
      api
        .get<UpdateInfo>("/api/system/update")
        .then((current) => {
          setInfo(current);
          setPhase(phaseOf(current) ?? "ask");
          setOpen(true);
        })
        .catch(fail);
    };
    load();
    const timer = window.setInterval(load, 30 * 60 * 1000);
    window.addEventListener(OPEN_UPDATE_EVENT, openFromSettings);
    return () => {
      window.clearInterval(timer);
      window.removeEventListener(OPEN_UPDATE_EVENT, openFromSettings);
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [allowed]);

  // Follow the download, then wait until the new version answers.
  useEffect(() => {
    if (phase !== "installing" && phase !== "restarting") return;
    const target = info?.latest;
    let started = Date.now();
    const timer = window.setInterval(async () => {
      if (phase === "installing") {
        try {
          const current = await api.get<UpdateInfo>("/api/system/update");
          setInfo(current);
          if (current.state === "FAILED") setPhase("failed");
          else if (current.state === "RESTARTING") setPhase("restarting");
        } catch {
          setPhase("restarting"); // the server is already going down
        }
        return;
      }
      try {
        const status = await api.get<{ version: string }>("/api/auth/status");
        if (status.version === target) {
          setPhase("done");
          window.setTimeout(() => window.location.reload(), 1200);
        }
      } catch {
        /* still restarting */
      }
      if (Date.now() - started > 4 * 60 * 1000) {
        started = Date.now();
        setInfo((current) =>
          current && { ...current, message: "NexoNet antwortet noch nicht. Prüfe das Log auf dem Server (journalctl -u nexonet -n 50)." },
        );
      }
    }, 1500);
    return () => window.clearInterval(timer);
  }, [phase, info?.latest]);

  if (!allowed || !open || !info) return null;

  const install = async () => {
    setPhase("installing");
    try {
      setInfo(await api.post<UpdateInfo>("/api/system/update/install"));
    } catch (e) {
      fail(e);
      setPhase("ask");
    }
  };

  const later = () => {
    if (info.latest) dismiss(info.latest);
    setOpen(false);
  };

  const busy = phase === "installing" || phase === "restarting" || phase === "done";

  return (
    <Modal
      title={info.available ? `NexoNet ${info.latest} ist da` : "NexoNet ist aktuell"}
      onClose={() => !busy && setOpen(false)}
      wide
      footer={
        phase === "ask" && info.available ? (
          <>
            <button className="btn ghost" onClick={later}>
              Später
            </button>
            {!info.blocker && (
              <button className="btn primary" onClick={install}>
                Installieren und neu starten
              </button>
            )}
          </>
        ) : busy ? null : (
          <button className="btn" onClick={() => setOpen(false)}>
            Schließen
          </button>
        )
      }
    >
      {phase === "ask" && (
        <>
          <p>
            Installiert ist {info.current}
            {info.available ? "." : `, das ist die neueste Version${info.latest ? "" : " (noch nicht geprüft)"}.`}
            {info.url && info.available && (
              <>
                {" "}
                <a href={info.url} target="_blank" rel="noreferrer">
                  Release auf GitHub
                </a>
              </>
            )}
          </p>
          {info.available && info.notes && <ReleaseNotes text={info.notes} />}
          {info.blocker ? (
            <Notice>{info.blocker}</Notice>
          ) : (
            info.available && (
              <p className="muted small">
                NexoNet lädt die neue Version, prüft die Prüfsumme und startet neu. Laufende Server werden dabei sauber
                gestoppt und danach automatisch wieder gestartet – Spieler fliegen kurz raus. Worker-Nodes ziehen von
                selbst nach.
              </p>
            )
          )}
        </>
      )}
      {phase === "installing" && (
        <>
          <p>{info.message ?? "Lade die neue Version …"}</p>
          <Bar value={Math.max(0, info.progress)} max={100} />
        </>
      )}
      {phase === "restarting" && (
        <>
          <p>{info.message ?? `NexoNet ${info.latest} startet neu …`}</p>
          <p className="muted small">Die Seite lädt von selbst neu, sobald das Panel wieder erreichbar ist.</p>
        </>
      )}
      {phase === "done" && <p>NexoNet {info.latest} läuft. Die Seite lädt neu …</p>}
      {phase === "failed" && <Notice kind="error">{info.message ?? "Das Update ist fehlgeschlagen."}</Notice>}
    </Modal>
  );
}
