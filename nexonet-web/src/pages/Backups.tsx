import { useCallback, useEffect, useState } from "react";
import { api, enc } from "../api";
import { can, useAuth } from "../auth";
import { bytes, dateTime } from "../format";
import { useLiveEvents } from "../live";
import { Check, Empty, Modal, Notice, PageHeader, useFeedback } from "../ui";

interface BackupEntry {
  service: string;
  file: string;
  createdAt: number;
  size: number;
}

interface BackupCandidate {
  name: string;
  local: boolean;
}

interface DynamicTask {
  name: string;
  enabled: boolean;
  running: number;
}

interface RestorePlan {
  task: string;
  file: string;
  createdAt: number;
  taskExists: boolean;
  taskEnabled: boolean;
  taskRunning: number;
  templates: { name: string; exists: boolean; usedBy: string[]; running: string[]; shared: boolean }[];
  nodes: { name: string; inBackup: boolean; registered: boolean; connected: boolean; files: number }[];
}

interface ExportInfo {
  exports: BackupEntry[];
  running: string[];
  nodes: { name: string; connected: boolean }[];
  netdb: "OFF" | "MANAGED" | "EXTERNAL";
  locked: boolean;
}

interface ImportStatus {
  result: { appliedAt: number; version: string; exportedAt: number; head: string; excludedNodes: string[] } | null;
  failed: string;
  nodes: { node: string; connected: boolean; staticServices: string[]; persistentTasks: string[]; lastError: string }[];
  netdb: string[];
  netdbKind: string;
  netdbError: string;
}

interface Schedule {
  task: string;
  config: { enabled: boolean; time: string; zone: string };
  status: Record<string, string>;
}

export default function Backups() {
  const [backups, setBackups] = useState<BackupEntry[]>([]);
  const [databaseBackups, setDatabaseBackups] = useState<BackupEntry[]>([]);
  const [dynamicBackups, setDynamicBackups] = useState<BackupEntry[]>([]);
  const [dynamicTasks, setDynamicTasks] = useState<DynamicTask[]>([]);
  const [dynamicSelected, setDynamicSelected] = useState("");
  const [candidates, setCandidates] = useState<BackupCandidate[]>([]);
  const [schedules, setSchedules] = useState<Schedule[]>([]);
  const [selected, setSelected] = useState("");
  const [loaded, setLoaded] = useState(false);
  const [exportInfo, setExportInfo] = useState<ExportInfo | null>(null);
  const [importStatus, setImportStatus] = useState<ImportStatus | null>(null);
  const [restoring, setRestoring] = useState<BackupEntry | null>(null);
  const [exporting, setExporting] = useState(false);
  const { fail, toast, confirm } = useFeedback();
  const { me } = useAuth();
  // whole-network parts: only for accounts without an access limit
  const unlimited = !!me && (me.access ?? []).length === 0;
  const canExport = unlimited && can(me, "settings.manage");

  const load = useCallback(async () => {
    try {
      const [entries, services, plans, databases, dynamic, tasks] = await Promise.all([
        api.get<BackupEntry[]>("/api/backups"),
        api.get<BackupCandidate[]>("/api/backups/candidates"),
        api.get<Schedule[]>("/api/backups/schedules"),
        unlimited ? api.get<BackupEntry[]>("/api/database-backups") : Promise.resolve([]),
        api.get<BackupEntry[]>("/api/dynamic-backups"),
        api.get<DynamicTask[]>("/api/dynamic-backups/tasks"),
      ]);
      setBackups(entries);
      setDatabaseBackups(databases);
      setDynamicBackups(dynamic);
      setDynamicTasks(tasks);
      setDynamicSelected((value) => tasks.some((task) => task.name === value) ? value : tasks[0]?.name ?? "");
      setCandidates(services);
      setSchedules(plans);
      setSelected((value) => services.some((service) => service.name === value) ? value : services[0]?.name ?? "");
      setExportInfo(canExport ? await api.get<ExportInfo>("/api/export") : null);
      setImportStatus(unlimited ? await api.get<ImportStatus>("/api/import") : null);
      setLoaded(true);
    } catch (error) {
      fail(error);
    }
  }, [fail, unlimited, canExport]);

  useEffect(() => {
    void load();
  }, [load]);

  useLiveEvents("jobs", (data) => {
    const job = data as { title?: string; state?: string };
    if (job.state === "DONE" || job.state === "FAILED") void load();
  });

  const create = async () => {
    try {
      await api.post("/api/backups", { service: selected });
      toast("Backup gestartet. Den Fortschritt findest du bei den Jobs oben.");
    } catch (error) {
      fail(error);
    }
  };

  const restore = async (backup: BackupEntry) => {
    if (!(await confirm({
      title: `Backup von ${backup.service} wiederherstellen?`,
      text: "Der Service muss manuell gestoppt sein. Seine aktuellen Dateien bleiben auf seiner Node in einem separaten Sicherheitsordner erhalten; das Backup ersetzt anschließend den Service-Ordner. Bei einem Verbindungsabbruch das Ergebnis vor dem Neustart auf der Node prüfen.",
      confirm: "Wiederherstellen",
      danger: true,
    }))) return;
    try {
      await api.post(`/api/backups/${enc(backup.service)}/${enc(backup.file)}/restore`);
      toast("Wiederherstellung gestartet. Fortschritt und Sicherheitsordner stehen bei den Aufträgen.");
    } catch (error) {
      fail(error);
    }
  };

  const createDatabaseBackup = async () => {
    try {
      await api.post("/api/database-backups");
      toast("Datenbank-Backup gestartet. Den Fortschritt findest du bei den Jobs oben.");
    } catch (error) {
      fail(error);
    }
  };

  const createDynamicBackup = async () => {
    try {
      await api.post("/api/dynamic-backups", { task: dynamicSelected });
      toast("Dynamisches Backup gestartet. Den Fortschritt findest du bei den Jobs oben.");
    } catch (error) {
      fail(error);
    }
  };

  const deliver = async (node: string) => {
    try {
      await api.post(`/api/import/nodes/${enc(node)}/deliver`);
      toast(`Daten für ${node} werden zugestellt. Den Fortschritt findest du bei den Jobs oben.`);
    } catch (error) {
      fail(error);
    }
  };

  const discardNode = async (node: string) => {
    if (!(await confirm({
      title: `Import-Daten für ${node} verwerfen?`,
      text: "Die Serverdateien dieser Node aus dem Export werden gelöscht und nicht mehr zugestellt. Das lässt sich nur mit einem neuen Import rückgängig machen.",
      confirm: "Verwerfen",
      danger: true,
    }))) return;
    try {
      setImportStatus(await api.post<ImportStatus>(`/api/import/nodes/${enc(node)}/discard`));
    } catch (error) {
      fail(error);
    }
  };

  const restoreNetdb = async () => {
    if (!(await confirm({
      title: "Netzwerk-Datenbank einspielen?",
      text: "Die Datenbanken aus dem Export ersetzen gleichnamige Datenbanken im verwalteten Container. Andere Datenbanken bleiben unberührt.",
      confirm: "Einspielen",
      danger: true,
    }))) return;
    try {
      await api.post("/api/import/netdb/restore");
      toast("Die Datenbanken werden eingespielt. Den Fortschritt findest du bei den Jobs oben.");
    } catch (error) {
      fail(error);
    }
  };

  const discardNetdb = async () => {
    if (!(await confirm({
      title: "Datenbank-Dumps verwerfen?",
      text: "Die Dumps aus dem Export werden gelöscht. Die Netzwerk-Datenbank bleibt, wie sie ist.",
      confirm: "Verwerfen",
      danger: true,
    }))) return;
    try {
      setImportStatus(await api.post<ImportStatus>("/api/import/netdb/discard"));
    } catch (error) {
      fail(error);
    }
  };

  const saveSchedule = async (schedule: Schedule) => {
    try {
      await api.put(`/api/backups/schedules/${enc(schedule.task)}`, schedule.config);
      toast(`Backup-Zeitplan für ${schedule.task} gespeichert`);
    } catch (error) {
      fail(error);
    }
  };

  const editSchedule = (task: string, change: Partial<Schedule["config"]>) => {
    setSchedules((items) => items.map((item) => item.task === task
      ? { ...item, config: { ...item.config, ...change } } : item));
  };

  return (
    <>
      <PageHeader title="Backups" sub="Sicherungen von statischen Services und dynamischen Tasks." />
      <Notice>
        Statische Services müssen manuell gestoppt sein. Worker benötigen
        dieselbe NexoNet-Version wie die Head-Node.
        Während der Sicherung keine Dateien außerhalb des Panels bearbeiten. Zeitpläne stoppen oder
        starten keine Server. Für laufende Server: im Task unter Automatischer Neustart „Beim Neustart ein
        Backup erstellen“ – dann wird gestoppt, gesichert und wieder gestartet.
      </Notice>
      {importStatus && <ImportSection status={importStatus} onDeliver={deliver} onDiscard={discardNode}
        onRestoreNetdb={restoreNetdb} onDiscardNetdb={discardNetdb} />}
      <div className="row" style={{ margin: "16px 0" }}>
        <select value={selected} onChange={(event) => setSelected(event.target.value)} aria-label="Service">
          {candidates.length === 0 && <option value="">Kein geeigneter Service</option>}
          {candidates.map((service) => <option key={service.name} value={service.name}>{service.name}</option>)}
        </select>
        <button className="btn primary" disabled={!selected} onClick={create}>Backup erstellen</button>
        <button className="btn" onClick={() => void load()}>Aktualisieren</button>
      </div>
      <p className="muted small">Pro Service bleiben die letzten fünf erfolgreich erstellten Backups erhalten.</p>
      <h2 style={{ marginTop: 28 }}>Dynamische Tasks</h2>
      <p className="muted small">
        Sichert die Task-Konfiguration, verwendete Templates und dauerhafte Task-Dateien aller registrierten
        Nodes, nicht die temporären Laufzeitordner. Task deaktivieren, alle seine Services stoppen und alle
        Nodes verbinden. Templates und dauerhafte Dateien während der Sicherung nicht bearbeiten.
        Beim Wiederherstellen wählst du, welche Templates ersetzt werden; die bisherigen Dateien bleiben
        in einem Sicherheitsordner erhalten.
      </p>
      <div className="row">
        <select value={dynamicSelected} onChange={(event) => setDynamicSelected(event.target.value)} aria-label="Dynamischer Task">
          {dynamicTasks.length === 0 && <option value="">Kein dynamischer Task</option>}
          {dynamicTasks.map((task) => <option key={task.name} value={task.name}>
            {task.name}{task.enabled ? " (aktiv)" : ""}{task.running ? ` (${task.running} laufend)` : ""}
          </option>)}
        </select>
        <button className="btn" disabled={!dynamicSelected || dynamicTasks.some((task) =>
          task.name === dynamicSelected && (task.enabled || task.running > 0))}
          onClick={() => void createDynamicBackup()}>Dynamisches Backup erstellen</button>
      </div>
      {dynamicBackups.map((backup) => (
        <div className="row" key={`${backup.service}/${backup.file}`} style={{ marginTop: 8 }}>
          <span>{backup.service} · {dateTime(backup.createdAt)} · {bytes(backup.size)}</span>
          <a className="btn small" href={`/api/dynamic-backups/${enc(backup.service)}/${enc(backup.file)}`}>Herunterladen</a>
          <button className="btn small" onClick={() => setRestoring(backup)}>Wiederherstellen</button>
        </div>
      ))}
      {restoring && <DynamicRestoreDialog backup={restoring} onClose={() => setRestoring(null)}
        onStarted={() => { setRestoring(null); toast("Wiederherstellung gestartet. Fortschritt und Sicherheitsordner stehen bei den Jobs oben."); }} />}
      {exportInfo && (
        <>
          <h2 style={{ marginTop: 28 }}>Vollständiger Export</h2>
          <p className="muted small">
            Das ganze NexoNet in einer Datei: Datenbank mit Benutzern, Rollen, Tasks und Einstellungen, Konfiguration,
            Templates, eigene Software, die Dateien aller statischen Services und die dauerhaften Task-Dateien aller
            Nodes sowie die verwaltete Netzwerk-Datenbank. Während des Exports sind alle Server gestoppt und das Panel
            nimmt keine Änderungen an. Importieren lässt er sich nur bei einer neuen Installation, im Einrichtungsschritt
            mit dem Setup-Code. Die Datei enthält Passwort-Hashes und Zugangsdaten – sicher aufbewahren.
          </p>
          <div className="row">
            <button className="btn" disabled={exportInfo.locked} onClick={() => setExporting(true)}>Export erstellen</button>
            {exportInfo.locked && <span className="muted small">Gerade läuft ein Export.</span>}
          </div>
          {exportInfo.exports.map((entry) => (
            <div className="row" key={entry.file} style={{ marginTop: 8 }}>
              <span>{dateTime(entry.createdAt)} · {bytes(entry.size)}</span>
              <a className="btn small" href={`/api/export/${enc(entry.file)}`}>Herunterladen</a>
            </div>
          ))}
          {exporting && <ExportDialog info={exportInfo} onClose={() => setExporting(false)}
            onStarted={() => { setExporting(false); toast("Export gestartet. Den Fortschritt findest du bei den Jobs oben."); }} />}
        </>
      )}
      {unlimited && <>
      <h2 style={{ marginTop: 28 }}>NexoNet-Datenbank</h2>
      <p className="muted small">
        Nur die SQLite-Datenbank der Head-Node, einschließlich Benutzerkonten und Einstellungen.
        Kein vollständiges NexoNet-Backup: Konfiguration, Templates, Serverdateien und Netzwerkdatenbanken
        sind nicht enthalten. Für ein komplettes Backup nimm den vollständigen Export. Die Archive enthalten sensible Daten.
      </p>
      <button className="btn" onClick={() => void createDatabaseBackup()}>Datenbank-Backup erstellen</button>
      {databaseBackups.map((backup) => (
        <div className="row" key={backup.file} style={{ marginTop: 8 }}>
          <span>{dateTime(backup.createdAt)} · {bytes(backup.size)}</span>
          <a className="btn small" href={`/api/database-backups/${enc(backup.file)}`}>Herunterladen</a>
        </div>
      ))}
      </>}
      <h2 style={{ marginTop: 28 }}>Geplante Backups</h2>
      <p className="muted small">
        Täglich nach der eingestellten Uhrzeit. Dynamische Tasks müssen deaktiviert und ihre Services gestoppt sein.
        Laufende oder nicht erreichbare Services werden nicht gesichert;
        fehlgeschlagene Versuche werden nach fünf Minuten erneut versucht.
      </p>
      {schedules.map((schedule) => (
        <div className="panel" key={schedule.task} style={{ marginBottom: 12, padding: 14 }}>
          <div className="row">
            <strong>{schedule.task}</strong>
            <label><input type="checkbox" checked={schedule.config.enabled}
              onChange={(event) => editSchedule(schedule.task, { enabled: event.target.checked })} /> Aktiv</label>
            <input aria-label={`Uhrzeit ${schedule.task}`} type="time" value={schedule.config.time}
              onChange={(event) => editSchedule(schedule.task, { time: event.target.value })} />
            <input aria-label={`Zeitzone ${schedule.task}`} value={schedule.config.zone}
              onChange={(event) => editSchedule(schedule.task, { zone: event.target.value })} />
            <button className="btn small" onClick={() => void saveSchedule(schedule)}>Speichern</button>
          </div>
          {Object.entries(schedule.status).map(([name, status]) =>
            <div className="muted small" key={name}>{name}: {status || "Noch kein geplanter Versuch"}</div>)}
        </div>
      ))}
      <div className="table-wrap">
        <table className="table">
          <thead><tr><th>Service</th><th>Erstellt</th><th>Größe</th><th /></tr></thead>
          <tbody>
            {backups.map((backup) => (
              <tr key={`${backup.service}/${backup.file}`}>
                <td>{backup.service}</td><td>{dateTime(backup.createdAt)}</td><td>{bytes(backup.size)}</td>
                <td className="actions">
                  <a className="btn small" href={`/api/backups/${enc(backup.service)}/${enc(backup.file)}`}>Herunterladen</a>
                  <button className="btn small" disabled={!candidates.some((service) => service.name === backup.service)} onClick={() => void restore(backup)}>
                    Wiederherstellen
                  </button>
                </td>
              </tr>
            ))}
          </tbody>
        </table>
        {loaded && backups.length === 0 && <Empty title="Noch keine Backups vorhanden" />}
      </div>
    </>
  );
}

function DynamicRestoreDialog({ backup, onClose, onStarted }: { backup: BackupEntry; onClose: () => void; onStarted: () => void }) {
  const { fail } = useFeedback();
  const [plan, setPlan] = useState<RestorePlan | null>(null);
  const [templates, setTemplates] = useState<string[]>([]);
  const [skip, setSkip] = useState<string[]>([]);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const base = `/api/dynamic-backups/${enc(backup.service)}/${enc(backup.file)}`;

  useEffect(() => {
    api.get<RestorePlan>(`${base}/plan`).then((p) => {
      setPlan(p);
      // templates nobody else uses are replaced by default, shared ones only on purpose
      setTemplates(p.templates.filter((t) => !t.shared).map((t) => t.name));
      setSkip(p.nodes.filter((n) => !n.registered).map((n) => n.name));
    }).catch((err) => setError(err instanceof Error ? err.message : String(err)));
  }, [base]);

  const toggle = (list: string[], name: string, on: boolean) => on ? [...list, name] : list.filter((n) => n !== name);
  const blockedTemplate = plan?.templates.find((t) => templates.includes(t.name) && t.running.length > 0);
  const missingNode = plan?.nodes.find((n) => !skip.includes(n.name) && (!n.registered || !n.connected));
  const taskBlocked = !!plan && plan.taskExists && (plan.taskEnabled || plan.taskRunning > 0);

  const start = async () => {
    setBusy(true);
    try {
      await api.post(`${base}/restore`, { templates, skipNodes: skip });
      onStarted();
    } catch (err) {
      fail(err);
    } finally {
      setBusy(false);
    }
  };

  return (
    <Modal title={`${backup.service} wiederherstellen`} onClose={onClose} wide footer={
      <>
        <button className="btn ghost" onClick={onClose}>Abbrechen</button>
        <button className="btn primary danger" disabled={!plan || busy || taskBlocked || !!blockedTemplate || !!missingNode}
          onClick={() => void start()}>Wiederherstellen</button>
      </>
    }>
      {error && <Notice kind="error">{error}</Notice>}
      {!plan && !error && <p className="muted">Backup wird gelesen …</p>}
      {plan && (
        <>
          <p className="muted small">
            Backup vom {dateTime(plan.createdAt)}. {plan.taskExists
              ? "Die Task-Konfiguration wird ersetzt und der Task bleibt danach deaktiviert."
              : "Den Task gibt es nicht mehr – er wird deaktiviert neu angelegt."}
            {" "}Ersetzte Dateien bleiben in einem Sicherheitsordner neben dem Original; den Pfad zeigt der Job.
          </p>
          {taskBlocked && <Notice kind="error">
            Deaktiviere den Task und stoppe alle seine Services{plan.taskRunning ? ` (${plan.taskRunning} laufen)` : ""}.
          </Notice>}
          <h3>Templates</h3>
          {plan.templates.length === 0 && <p className="muted small">Das Backup enthält keine Templates.</p>}
          {plan.templates.map((t) => (
            <Check key={t.name} checked={templates.includes(t.name)}
              onChange={(on) => setTemplates((list) => toggle(list, t.name, on))}
              label={`${t.name} ${t.exists ? "ersetzen" : "anlegen"}`}
              hint={[
                t.shared ? `Auch genutzt von ${t.usedBy.filter((u) => u !== plan.task).join(", ")}.` : "",
                t.running.length ? `Erst stoppen: ${t.running.join(", ")}.` : "",
                t.shared && !t.running.length ? "Alle betroffenen Tasks bleiben während der Wiederherstellung gesperrt." : "",
                !templates.includes(t.name) && t.exists ? "Bleibt, wie es ist." : "",
              ].filter(Boolean).join(" ") || undefined} />
          ))}
          {blockedTemplate && <Notice kind="error">
            {blockedTemplate.name} wird gerade benutzt. Stoppe {blockedTemplate.running.join(", ")} oder lass das Template aus.
          </Notice>}
          <h3>Nodes</h3>
          {plan.nodes.map((n) => {
            const state = !n.registered ? "nicht mehr registriert" : !n.connected ? "offline" : n.inBackup
              ? n.files ? `${n.files} Dateien im Backup` : "im Backup ohne dauerhafte Dateien" : "nicht im Backup – dauerhafte Dateien werden geleert";
            return (
              <Check key={n.name} checked={!skip.includes(n.name)} disabled={!n.registered}
                onChange={(on) => setSkip((list) => toggle(list, n.name, !on))}
                label={`${n.name} wiederherstellen`}
                hint={`${state}${skip.includes(n.name) ? ". Wird ausgelassen, seine Dateien bleiben unverändert." : ""}`} />
            );
          })}
          {missingNode && <Notice kind="error">
            {missingNode.name} ist nicht verbunden. Verbinde die Node oder lass sie ausdrücklich aus.
          </Notice>}
        </>
      )}
    </Modal>
  );
}

function ExportDialog({ info, onClose, onStarted }: { info: ExportInfo; onClose: () => void; onStarted: () => void }) {
  const { fail } = useFeedback();
  const offline = info.nodes.filter((n) => !n.connected).map((n) => n.name);
  const [exclude, setExclude] = useState<string[]>([]);
  const [withoutExternal, setWithoutExternal] = useState(false);
  const [stopServices, setStopServices] = useState(false);
  const [busy, setBusy] = useState(false);
  const runningBlocked = info.running.length > 0 && !stopServices;
  const missing = offline.filter((n) => !exclude.includes(n));
  const externalBlocked = info.netdb === "EXTERNAL" && !withoutExternal;

  const start = async () => {
    setBusy(true);
    try {
      await api.post("/api/export", { excludeNodes: exclude, excludeExternalDatabase: withoutExternal, stopServices });
      onStarted();
    } catch (err) {
      fail(err);
    } finally {
      setBusy(false);
    }
  };

  return (
    <Modal title="Vollständigen Export erstellen" onClose={onClose} footer={
      <>
        <button className="btn ghost" onClick={onClose}>Abbrechen</button>
        <button className="btn primary" disabled={busy || missing.length > 0 || externalBlocked || runningBlocked} onClick={() => void start()}>
          Export starten
        </button>
      </>
    }>
      <Check checked={stopServices} onChange={setStopServices} label="Laufende Services für den Export stoppen"
        hint={info.running.length
          ? `Läuft gerade: ${info.running.join(", ")}. Spieler werden vorher benachrichtigt; danach starten die Tasks wie gewohnt wieder.`
          : "Gerade läuft nichts. Während des Exports sind Starts gesperrt."} />
      {runningBlocked && <Notice kind="error">
        Für einen konsistenten Export darf nichts laufen. Stoppe die Services selbst oder lass sie vom Export stoppen.
      </Notice>}
      <h3>Nodes</h3>
      {info.nodes.map((n) => (
        <Check key={n.name} checked={!exclude.includes(n.name)}
          onChange={(on) => setExclude((list) => on ? list.filter((x) => x !== n.name) : [...list, n.name])}
          label={n.name} hint={n.connected ? "Verbunden" : "Offline – nur möglich, wenn du sie ausdrücklich auslässt"} />
      ))}
      {exclude.length > 0 && <p className="muted small">
        Ausgelassene Nodes werden im Export vermerkt. Ihre Serverdateien fehlen nach einem Import.
      </p>}
      {info.netdb === "EXTERNAL" && (
        <>
          <h3>Netzwerk-Datenbank</h3>
          <Check checked={withoutExternal} onChange={setWithoutExternal} label="Ohne die externe Datenbank exportieren"
            hint="NexoNet kann eine externe Datenbank nicht sichern. Die Zugangsdaten sind im Export, die Daten nicht – sichere sie selbst." />
        </>
      )}
      {info.netdb === "MANAGED" && <p className="muted small">Die verwaltete Netzwerk-Datenbank wird als SQL-Dump mitgesichert.</p>}
    </Modal>
  );
}

function ImportSection({ status, onDeliver, onDiscard, onRestoreNetdb, onDiscardNetdb }: {
  status: ImportStatus;
  onDeliver: (node: string) => void;
  onDiscard: (node: string) => void;
  onRestoreNetdb: () => void;
  onDiscardNetdb: () => void;
}) {
  if (!status.result && !status.failed && status.nodes.length === 0 && status.netdb.length === 0) return null;
  return (
    <div className="panel" style={{ margin: "16px 0", padding: 14 }}>
      <h2 style={{ marginTop: 0 }}>Import</h2>
      {status.failed && <Notice kind="error">Der letzte Import wurde nicht übernommen: {status.failed}</Notice>}
      {status.result && <p className="muted small">
        Export von NexoNet {status.result.version} vom {dateTime(status.result.exportedAt)} am {dateTime(status.result.appliedAt)} übernommen.
        {status.result.excludedNodes.length > 0 && ` Beim Export ausgelassen: ${status.result.excludedNodes.join(", ")}.`}
      </p>}
      {status.nodes.map((n) => (
        <div key={n.node} style={{ marginTop: 10 }}>
          <div className="row">
            <strong>{n.node}</strong>
            <span className={`tag ${n.connected ? "green" : "yellow"}`}>{n.connected ? "verbunden" : "wartet auf Verbindung"}</span>
            <button className="btn small" disabled={!n.connected} onClick={() => onDeliver(n.node)}>Jetzt zustellen</button>
            <button className="btn small ghost" onClick={() => onDiscard(n.node)}>Verwerfen</button>
          </div>
          <div className="muted small">
            {[n.staticServices.length ? `Statisch: ${n.staticServices.join(", ")}` : "",
              n.persistentTasks.length ? `Dauerhafte Dateien: ${n.persistentTasks.join(", ")}` : ""].filter(Boolean).join(". ")}.
            {" "}Services dieser Node starten erst, wenn ihre Daten angekommen sind. Die Worker-Node muss dafür auf diese Head-Node zeigen.
          </div>
          {n.lastError && <Notice kind="error">Zustellung fehlgeschlagen: {n.lastError}</Notice>}
        </div>
      ))}
      {status.netdb.length > 0 && (
        <div style={{ marginTop: 10 }}>
          <div className="row">
            <strong>Netzwerk-Datenbank ({status.netdbKind})</strong>
            <span className="muted small">{status.netdb.join(", ")}</span>
            <button className="btn small" onClick={onRestoreNetdb}>Einspielen</button>
            <button className="btn small ghost" onClick={onDiscardNetdb}>Verwerfen</button>
          </div>
          {status.netdbError && <Notice kind="error">{status.netdbError}</Notice>}
        </div>
      )}
    </div>
  );
}
