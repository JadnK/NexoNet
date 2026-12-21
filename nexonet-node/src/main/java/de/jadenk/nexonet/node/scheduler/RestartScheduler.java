package de.jadenk.nexonet.node.scheduler;

import de.jadenk.nexonet.node.service.ServiceInfo;
import de.jadenk.nexonet.node.service.ServiceManager;
import de.jadenk.nexonet.node.service.ServiceState;
import de.jadenk.nexonet.node.settings.SettingsService;
import de.jadenk.nexonet.node.task.ServiceTask;
import de.jadenk.nexonet.node.task.TaskService;
import de.jadenk.nexonet.node.util.Json;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Locale;
import java.util.Set;
import java.util.HashSet;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Schedules each task once per local date, including during daylight-saving transitions. */
public final class RestartScheduler {
    private static final Logger LOG = LoggerFactory.getLogger(RestartScheduler.class);
    private static final long MOVE_WAIT_SECONDS = 10;
    private final TaskService tasks;
    private final ServiceManager services;
    private final SettingsService settings;
    private final Map<String, String> pending = new ConcurrentHashMap<>();
    private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "nexonet-restarts");
        thread.setDaemon(true);
        return thread;
    });

    public RestartScheduler(TaskService tasks, ServiceManager services, SettingsService settings) {
        this.tasks = tasks;
        this.services = services;
        this.settings = settings;
    }

    public void start() {
        executor.scheduleWithFixedDelay(this::tick, 0, 1, TimeUnit.SECONDS);
    }

    public void stop() {
        executor.shutdownNow();
    }

    private void tick() {
        try {
            Instant now = Instant.now();
            for (ServiceTask task : tasks.list()) {
                try {
                    schedule(task, now);
                } catch (RuntimeException e) {
                    LOG.warn("Neustart-Zeitplan für {} fehlgeschlagen: {}", task.name, e.getMessage(), e);
                }
            }
        } catch (RuntimeException e) {
            LOG.warn("Neustart-Zeitplan fehlgeschlagen: {}", e.getMessage(), e);
        }
    }

    void schedule(ServiceTask task, Instant now) {
        ServiceTask.AutoRestart config = task.autoRestart;
        if (config == null || !config.enabled) return;
        ZoneId zone = ZoneId.of(config.zone);
        LocalDate today = now.atZone(zone).toLocalDate();
        for (LocalDate day : new LocalDate[]{today, today.plusDays(1)}) {
            if (!config.days.contains(day.getDayOfWeek().getValue())) continue;
            long delay = delayMillis(config, day, now);
            if (delay < -2000 || delay > config.warningSeconds * 1000L) continue;
            String marker = "restart.last." + task.name.toLowerCase(Locale.ROOT);
            if (settings.get(marker).equals(day.toString())) continue;
            String snapshot = Json.write(config);
            String pendingKey = marker + ":" + day;
            if (snapshot.equals(pending.put(pendingKey, snapshot))) continue;
            Instant target = day.atTime(LocalTime.parse(config.time)).atZone(zone).toInstant();
            java.util.List<ServiceInfo> scheduled = services.byTask(task.name).stream()
                    .filter(info -> info.state == ServiceState.RUNNING).toList();
            for (ServiceInfo info : scheduled) {
                long remaining = Duration.between(now, target).toMillis();
                if (remaining > 0) {
                    try {
                        services.announceServiceRestart(info, (int) Math.max(1, Math.min(120, (remaining + 999) / 1000)), config.message);
                    } catch (IOException | RuntimeException e) {
                        LOG.warn("Neustart-Hinweis an {} fehlgeschlagen: {}", info.name, e.getMessage());
                    }
                }
            }
            long remaining = Math.max(0, Duration.between(now, target).toMillis());
            if (config.movePlayers && scheduled.stream().anyMatch(info -> !info.proxy() && !info.standalone)) {
                long moveDelay = moveDelayMillis(remaining);
                for (ServiceInfo info : scheduled) {
                    if (!info.proxy() && !info.standalone) {
                        long startedAt = info.startedAt;
                        executor.schedule(() -> evacuate(task.name, info.name, startedAt, snapshot, target), moveDelay, TimeUnit.MILLISECONDS);
                    }
                }
                remaining = moveDelay + TimeUnit.SECONDS.toMillis(MOVE_WAIT_SECONDS);
            }
            java.util.Map<String, Long> starts = new java.util.LinkedHashMap<>();
            scheduled.forEach(info -> starts.put(info.name, info.startedAt));
            executor.schedule(() -> {
                if (!pending.remove(pendingKey, snapshot)) return;
                var current = tasks.find(task.name);
                if (current.isEmpty() || !snapshot.equals(Json.write(current.get().autoRestart))) return;
                settings.set(marker, day.toString());
                ServiceManager.RestartBackup backup = services.restartBackup();
                if (current.get().autoRestart.backup && backup != null) {
                    // stopped servers are backed up as well; only the ones that ran are started again
                    java.util.List<String> running = starts.entrySet().stream()
                            .filter(e -> unchanged(task.name, e.getKey(), e.getValue(), snapshot))
                            .map(java.util.Map.Entry::getKey).toList();
                    backup.run(task.name, running);
                    return;
                }
                starts.forEach((name, startedAt) -> restart(task.name, name, startedAt, snapshot));
            }, remaining, TimeUnit.MILLISECONDS);
        }
    }

    static long delayMillis(ServiceTask.AutoRestart config, LocalDate day, Instant now) {
        ZonedDateTime target = day.atTime(LocalTime.parse(config.time)).atZone(ZoneId.of(config.zone));
        return Duration.between(now, target.toInstant()).toMillis();
    }

    static long moveDelayMillis(long remaining) {
        return Math.max(0, remaining - TimeUnit.SECONDS.toMillis(MOVE_WAIT_SECONDS));
    }

    private boolean unchanged(String taskName, String name, long startedAt, String snapshot) {
        var currentTask = tasks.find(taskName);
        var currentService = services.find(name);
        return !(currentTask.isEmpty() || !Json.write(currentTask.get().autoRestart).equals(snapshot)
                || currentService.isEmpty() || currentService.get().state != ServiceState.RUNNING
                || currentService.get().startedAt != startedAt);
    }

    private void evacuate(String taskName, String name, long startedAt, String snapshot, Instant target) {
        if (!unchanged(taskName, name, startedAt, snapshot)) return;
        try {
            Set<String> excluded = new HashSet<>();
            excluded.add(name);
            for (ServiceTask task : tasks.list()) {
                if (restartsNear(task.autoRestart, target)) {
                    services.byTask(task.name).forEach(info -> excluded.add(info.name));
                }
            }
            services.find(name).ifPresent(info -> services.evacuateService(info, excluded));
        } catch (RuntimeException e) {
            LOG.warn("Spieler-Verschiebung vor Neustart von {} fehlgeschlagen: {}", name, e.getMessage(), e);
        }
    }

    static boolean restartsNear(ServiceTask.AutoRestart config, Instant target) {
        if (config == null || !config.enabled) return false;
        ZoneId zone = ZoneId.of(config.zone);
        LocalDate day = target.atZone(zone).toLocalDate();
        for (LocalDate candidate : new LocalDate[]{day.minusDays(1), day, day.plusDays(1)}) {
            if (config.days.contains(candidate.getDayOfWeek().getValue())) {
                Instant scheduled = candidate.atTime(LocalTime.parse(config.time)).atZone(zone).toInstant();
                if (Math.abs(Duration.between(target, scheduled).toSeconds()) <= MOVE_WAIT_SECONDS) return true;
            }
        }
        return false;
    }

    private void restart(String taskName, String name, long startedAt, String snapshot) {
        if (!unchanged(taskName, name, startedAt, snapshot)) return;
        try {
            services.restart(name);
            LOG.info("{} wird planmäßig neu gestartet", name);
        } catch (IOException | RuntimeException e) {
            LOG.warn("Planmäßiger Neustart von {} fehlgeschlagen: {}", name, e.getMessage());
        }
    }
}
