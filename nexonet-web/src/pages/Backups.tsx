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

export default function Backups() {
  const [backups, setBackups] = useState<BackupEntry[]>([]);
  const [candidates, setCandidates] = useState<BackupCandidate[]>([]);
  const [selected, setSelected] = useState("");
  const [loaded, setLoaded] = useState(false);
  const { fail, toast, confirm } = useFeedback();

  const load = useCallback(async () => {
    try {
      const [entries, services] = await Promise.all([
        api.get<BackupEntry[]>("/api/backups"),
        api.get<BackupCandidate[]>("/api/backups/candidates"),
      ]);
      setBackups(entries);
      setCandidates(services);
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
      text: "Der Service muss manuell gestoppt sein. Seine aktuellen Dateien werden auf der Head-Node in einem separaten Sicherheitsordner behalten; das Backup ersetzt anschließend den Service-Ordner.",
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

  return (
    <>
      <PageHeader title="Backups" sub="Manuelle Sicherungen angehaltener statischer Services auf Head- und Worker-Nodes." />
      <Notice>
        Nur manuell gestoppte statische Services können derzeit gesichert werden. Worker benötigen
        dieselbe NexoNet-Version wie die Head-Node.
        Während der Sicherung keine Dateien außerhalb des Panels bearbeiten. Zeitpläne, dynamische Services
        und vollständige NexoNet-Backups sind noch nicht verfügbar. Wiederherstellung ist nur
        für manuell gestoppte statische Services auf der Head-Node möglich.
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
      <div className="table-wrap">
        <table className="table">
          <thead><tr><th>Service</th><th>Erstellt</th><th>Größe</th><th /></tr></thead>
          <tbody>
            {backups.map((backup) => (
              <tr key={`${backup.service}/${backup.file}`}>
                <td>{backup.service}</td><td>{dateTime(backup.createdAt)}</td><td>{bytes(backup.size)}</td>
                <td className="actions">
                  <a className="btn small" href={`/api/backups/${enc(backup.service)}/${enc(backup.file)}`}>Herunterladen</a>
                  <button className="btn small" disabled={!candidates.some((service) => service.name === backup.service && service.local)} onClick={() => void restore(backup)}>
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
