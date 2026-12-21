package de.jadenk.nexonet.node.backup;

import de.jadenk.nexonet.node.HeadServices;
import de.jadenk.nexonet.node.cluster.LocalNodeHandle;
import de.jadenk.nexonet.node.service.ServiceManager;
import java.io.IOException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The nightly restart with a backup: the task is locked and stopped, backed up – each static server, or the
 * dynamic task with templates and kept files of every node – and started again. A failed backup never keeps the
 * network down: the servers start anyway, the job and the backup status show what went wrong.
 */
public final class RestartBackup implements ServiceManager.RestartBackup {
    private static final Logger LOG = LoggerFactory.getLogger(RestartBackup.class);
    private final HeadServices s;
    private final BackupStore store;
    private final DynamicBackup dynamic;

    public RestartBackup(HeadServices s, BackupStore store, DynamicBackup dynamic) {
        this.s = s;
        this.store = store;
        this.dynamic = dynamic;
    }

    @Override
    public void run(String task, List<String> running) {
        s.jobs().submit("Neustart mit Backup " + task, "system", reporter -> {
            boolean isStatic = s.tasks().copy(task).map(t -> t.staticServices).orElse(false);
            String today = LocalDate.now(ZoneId.systemDefault()).toString();
            List<String> failures = new ArrayList<>();
            List<String> saved = new ArrayList<>();
            try {
                s.services().withTaskStopped(task, step -> reporter.progress(-1, step), () -> {
                    if (isStatic) {
                        for (String service : s.services().staticData(task).keySet()) {
                            backupStatic(service, today, saved, failures, reporter);
                        }
                    } else {
                        reporter.progress(-1, "Dynamisches Task-Backup wird erstellt");
                        String identity = "dynamic:" + task.toLowerCase(Locale.ROOT);
                        try {
                            var archive = dynamic.createWhileLocked(task);
                            s.settings().set(BackupScheduler.statusKey(identity), "Beim Neustart erfolgreich: " + today);
                            s.audit().system("backup.restart", task, archive.getFileName().toString());
                            saved.add(task);
                        } catch (IOException | RuntimeException e) {
                            s.settings().set(BackupScheduler.statusKey(identity), "Beim Neustart fehlgeschlagen: " + message(e));
                            failures.add(task + ": " + message(e));
                        }
                    }
                });
            } catch (IOException | RuntimeException e) {
                failures.add(message(e));
            }

            // dynamic tasks come back through the auto-scaler; static servers are started by name
            List<String> startFailures = new ArrayList<>();
            if (isStatic) {
                for (String service : running) {
                    if (s.services().find(service).isPresent()) continue;
                    try {
                        s.services().startStatic(service);
                    } catch (IOException | RuntimeException e) {
                        // the auto-scaler may have been quicker once the lock was lifted
                        if (s.services().find(service).isEmpty()) startFailures.add(service + ": " + message(e));
                    }
                }
            }

            StringBuilder done = new StringBuilder();
            done.append(saved.isEmpty() ? "Kein Backup erstellt" : "Gesichert: " + String.join(", ", saved));
            if (!failures.isEmpty()) done.append(". Backup fehlgeschlagen – ").append(String.join("; ", failures));
            if (!startFailures.isEmpty()) done.append(". Start fehlgeschlagen – ").append(String.join("; ", startFailures));
            done.append(isStatic ? ". Server wieder gestartet." : ". Der Task startet wieder wie eingestellt.");
            if (!failures.isEmpty() || !startFailures.isEmpty()) {
                s.audit().system("backup.restart.failed", task, done.toString());
                LOG.warn("Neustart mit Backup von {}: {}", task, done);
                throw new IOException(done.toString());
            }
            reporter.progress(1, done.toString());
        });
    }

    private void backupStatic(String service, String today, List<String> saved, List<String> failures,
                              de.jadenk.nexonet.node.jobs.JobManager.Reporter reporter) {
        try {
            s.services().withStaticFiles(service, false, (node, info) -> {
                reporter.progress(-1, "Backup von " + info.name + " wird erstellt und geprüft");
                var archive = node instanceof LocalNodeHandle local
                        ? store.create(info.name, local.host().files(info.name).root(), 5)
                        : store.createRemote(info.name, node, 5);
                s.settings().set(BackupScheduler.statusKey(info.name), "Beim Neustart erfolgreich: " + today);
                s.audit().system("backup.restart", info.name, archive.getFileName().toString());
                saved.add(info.name);
            });
        } catch (IOException | RuntimeException e) {
            s.settings().set(BackupScheduler.statusKey(service), "Beim Neustart fehlgeschlagen: " + message(e));
            failures.add(service + ": " + message(e));
        }
    }

    private static String message(Throwable e) {
        return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
    }
}
