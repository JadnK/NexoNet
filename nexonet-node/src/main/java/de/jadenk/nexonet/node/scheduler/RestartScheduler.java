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
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Schedules each task once per local date, including during daylight-saving transitions. */
public final class RestartScheduler {
    private static final Logger LOG = LoggerFactory.getLogger(RestartScheduler.class);
    private final TaskService tasks;
    private final ServiceManager services;
    private final SettingsService settings;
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

    private void schedule(ServiceTask task, Instant now) {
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
            settings.set(marker, day.toString());
            String snapshot = Json.write(config);
            Instant target = day.atTime(LocalTime.parse(config.time)).atZone(zone).toInstant();
            for (ServiceInfo info : services.byTask(task.name)) {
                if (info.state != ServiceState.RUNNING) continue;
                long remaining = Duration.between(Instant.now(), target).toMillis();
                if (remaining > 0) {
                    try {
                        services.announceServiceRestart(info, (int) Math.max(1, Math.min(120, (remaining + 999) / 1000)), config.message);
                    } catch (IOException | RuntimeException e) {
                        LOG.warn("Neustart-Hinweis an {} fehlgeschlagen: {}", info.name, e.getMessage());
                    }
                }
                long startedAt = info.startedAt;
                executor.schedule(() -> restart(task.name, info.name, startedAt, snapshot),
                        Math.max(0, Duration.between(Instant.now(), target).toMillis()), TimeUnit.MILLISECONDS);
            }
        }
    }

    static long delayMillis(ServiceTask.AutoRestart config, LocalDate day, Instant now) {
        ZonedDateTime target = day.atTime(LocalTime.parse(config.time)).atZone(ZoneId.of(config.zone));
        return Duration.between(now, target.toInstant()).toMillis();
    }

    private void restart(String taskName, String name, long startedAt, String snapshot) {
        var currentTask = tasks.find(taskName);
        var currentService = services.find(name);
        if (currentTask.isEmpty() || !Json.write(currentTask.get().autoRestart).equals(snapshot)
                || currentService.isEmpty() || currentService.get().state != ServiceState.RUNNING
                || currentService.get().startedAt != startedAt) return;
        try {
            services.restart(name);
            LOG.info("{} wird planmäßig neu gestartet", name);
        } catch (IOException | RuntimeException e) {
            LOG.warn("Planmäßiger Neustart von {} fehlgeschlagen: {}", name, e.getMessage());
        }
    }
}
