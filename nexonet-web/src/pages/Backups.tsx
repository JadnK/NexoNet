import { useCallback, useEffect, useState } from "react";
import { api, enc } from "../api";
import { bytes, dateTime } from "../format";
import { useLiveEvents } from "../live";
import { Empty, Notice, PageHeader, useFeedback } from "../ui";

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
  const { fail, toast, confirm } = useFeedback();

  const load = useCallback(async () => {
    try {
      const [entries, services, plans, databases, dynamic, tasks] = await Promise.all([
        api.get<BackupEntry[]>("/api/backups"),
        api.get<BackupCandidate[]>("/api/backups/candidates"),
        api.get<Schedule[]>("/api/backups/schedules"),
        api.get<BackupEntry[]>("/api/database-backups"),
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
      setLoaded(true);
    } catch (error) {
      fail(error);
    }
  }, [fail]);

  useEffect(() => {
    void load();
  }, [load]);

  useLiveEvents("jobs", (data) => {
    const job = data as { title?: string; state?: string };
    if (job.title?.startsWith("Backup ") && job.state === "DONE") void load();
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
        starten keine Server.
        Vollständige NexoNet-Backups sind noch nicht verfügbar. Wiederherstellung ist für
        manuell gestoppte statische Services auf Head und Worker möglich.
      </Notice>
      <div className="row" style={{ margin: "16px 0" }}>
        <select value={selected} onChange={(event) => setSelected(event.target.value)} aria-label="Service">
          {candidates.length === 0 && <option value="">Kein geeigneter Service</option>}
          {candidates.map((service) => <option key={service.name} value={service.name}>{service.name}</option>)}
        </select>
        <button className="btn primary" disabled={!selected} onClick={create}>Backup erstellen</button>
        <button className="btn" onClick={() => void load()}>Aktualisieren</button>
      </div>
      <p className="muted small">Pro Service bleiben die letzten fünf erfolgreich erstellten Backups erhalten.</p>
      <h2>Dynamische Tasks</h2>
      <p className="muted small">
        Sichert die Task-Konfiguration, verwendete Templates und dauerhafte Task-Dateien aller registrierten
        Nodes, nicht die temporären Laufzeitordner. Task deaktivieren, alle seine Services stoppen und alle
        Nodes verbinden. Templates und dauerhafte Dateien während der Sicherung nicht bearbeiten.
        Ein Import über das Panel ist noch nicht verfügbar.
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
        </div>
      ))}
      <h2>NexoNet-Datenbank</h2>
      <p className="muted small">
        Nur die SQLite-Datenbank der Head-Node, einschließlich Benutzerkonten und Einstellungen.
        Kein vollständiges NexoNet-Backup: Konfiguration, Templates, Serverdateien und Netzwerkdatenbanken
        sind nicht enthalten. Ein Import im Panel ist noch nicht verfügbar. Die Archive enthalten sensible Daten.
      </p>
      <button className="btn" onClick={() => void createDatabaseBackup()}>Datenbank-Backup erstellen</button>
      {databaseBackups.map((backup) => (
        <div className="row" key={backup.file} style={{ marginTop: 8 }}>
          <span>{dateTime(backup.createdAt)} · {bytes(backup.size)}</span>
          <a className="btn small" href={`/api/database-backups/${enc(backup.file)}`}>Herunterladen</a>
        </div>
      ))}
      <h2>Geplante Backups</h2>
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
