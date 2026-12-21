package de.jadenk.nexonet.node.backup;

import de.jadenk.nexonet.node.HeadServices;
import de.jadenk.nexonet.node.cluster.LocalNodeHandle;
import de.jadenk.nexonet.node.util.Json;
import java.time.Instant;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Executes daily schedules for services already stopped and held by the operator. */
public final class BackupScheduler {
    private static final Logger LOG = LoggerFactory.getLogger(BackupScheduler.class);
    private final HeadServices s;
    private final BackupStore store;
    private final DynamicBackup dynamic;
    private final Set<String> inFlight = ConcurrentHashMap.newKeySet();
    private final java.util.Map<String, Long> nextAttempt = new ConcurrentHashMap<>();
    private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "nexonet-backups");
        thread.setDaemon(true);
        return thread;
    });

    public BackupScheduler(HeadServices s, BackupStore store) {
        this(s, store, new DynamicBackup(s));
    }

    public BackupScheduler(HeadServices s, BackupStore store, DynamicBackup dynamic) {
        this.s = s;
        this.store = store;
        this.dynamic = dynamic;
    }

    public void start() {
        executor.scheduleWithFixedDelay(this::tick, 5, 60, TimeUnit.SECONDS);
    }

    public void stop() {
        executor.shutdownNow();
    }

    public static String configKey(String task) {
        return "backup.schedule." + task.toLowerCase(Locale.ROOT);
    }

    public static String statusKey(String service) {
        return "backup.status." + service.toLowerCase(Locale.ROOT);
    }

    public BackupSchedule schedule(String task) {
        String raw = s.settings().get(configKey(task));
        return raw.isEmpty() ? BackupSchedule.defaults() : Json.read(raw, BackupSchedule.class);
    }

    void tick() {
        try {
            for (var task : s.tasks().list()) {
                try {
                    var config = schedule(task.name);
                    var due = config.dueDate(Instant.now());
                    if (due == null) continue;
                    if (!task.staticServices) {
                        scheduleDynamic(task.name, config, due);
                        continue;
                    }
                    for (String service : s.services().staticData(task.name).keySet()) {
                        String marker = "backup.last." + service.toLowerCase(Locale.ROOT);
                        if (due.toString().equals(s.settings().get(marker))
                                || nextAttempt.getOrDefault(service, 0L) > System.currentTimeMillis()
                                || !inFlight.add(service)) continue;
                        nextAttempt.put(service, System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(5));
                        try {
                            s.jobs().submit("Geplantes Backup " + service, "system", reporter -> {
                                try {
                                    if (!schedule(task.name).equals(config)
                                            || !due.equals(schedule(task.name).dueDate(Instant.now()))) return;
                                    s.services().withStoppedStaticBackup(service, (node, info) -> {
                                        reporter.progress(-1, "Backup wird erstellt und geprüft");
                                        var archive = node instanceof LocalNodeHandle local
                                                ? store.create(info.name, local.host().files(info.name).root(), 5)
                                                : store.createRemote(info.name, node, 5);
                                        s.settings().set(marker, due.toString());
                                        s.settings().set(statusKey(service), "Erfolgreich: " + due);
                                        s.audit().system("backup.scheduled", info.name, archive.getFileName().toString());
                                    });
                                } catch (Exception e) {
                                    String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                                    s.settings().set(statusKey(service), "Fehlgeschlagen: " + message);
                                    throw e;
                                } finally {
                                    inFlight.remove(service);
                                }
                            });
                        } catch (RuntimeException e) {
                            inFlight.remove(service);
                            throw e;
                        }

                    }
                } catch (RuntimeException e) {
                    LOG.warn("Backup-Zeitplan für {} fehlgeschlagen: {}", task.name, e.getMessage(), e);
                }

            }
        } catch (RuntimeException e) {
            LOG.warn("Backup-Zeitplan fehlgeschlagen: {}", e.getMessage(), e);
        }
    }

    private void scheduleDynamic(String task, BackupSchedule config, java.time.LocalDate due) {
        String identity = "dynamic:" + task.toLowerCase(Locale.ROOT);
        String marker = "backup.dynamic.last." + task.toLowerCase(Locale.ROOT);
        if (due.toString().equals(s.settings().get(marker))
                || nextAttempt.getOrDefault(identity, 0L) > System.currentTimeMillis()
                || !inFlight.add(identity)) return;
        nextAttempt.put(identity, System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(5));
        try {
            s.jobs().submit("Geplantes Backup dynamischer Task " + task, "system", reporter -> {
                try {
                    if (!schedule(task).equals(config) || !due.equals(schedule(task).dueDate(Instant.now()))) return;
                    reporter.progress(-1, "Dynamisches Task-Backup wird erstellt");
                    var archive = dynamic.create(task);
                    s.settings().set(marker, due.toString());
                    s.settings().set(statusKey(identity), "Erfolgreich: " + due);
                    s.audit().system("backup.dynamic.scheduled", task, archive.getFileName().toString());
                } catch (Exception e) {
                    String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                    s.settings().set(statusKey(identity), "Fehlgeschlagen: " + message);
                    throw e;
                } finally {
                    inFlight.remove(identity);
                }
            });
        } catch (RuntimeException e) {
            inFlight.remove(identity);
            throw e;
        }
    }
}
