package de.jadenk.nexonet.node.scheduler;

import de.jadenk.nexonet.node.service.ServiceManager;
import de.jadenk.nexonet.node.settings.SettingsService;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class MaintenanceScheduler {
    private static final Logger LOG = LoggerFactory.getLogger(MaintenanceScheduler.class);
    private final SettingsService settings;
    private final ServiceManager services;
    private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "nexonet-maintenance");
        thread.setDaemon(true);
        return thread;
    });
    private Boolean active;

    public MaintenanceScheduler(SettingsService settings, ServiceManager services) {
        this.settings = settings;
        this.services = services;
    }

    public void start() {
        executor.scheduleWithFixedDelay(this::tick, 0, 1, TimeUnit.SECONDS);
    }

    public void stop() {
        executor.shutdownNow();
    }

    private void tick() {
        try {
            String config = settings.get("network.maintenanceSchedule");
            MaintenanceSchedule schedule = MaintenanceSchedule.parse(config);
            Instant now = Instant.now();
            boolean next = schedule.active(now);
            if (active == null || active != next) {
                active = next;
                services.refreshProxies();
            }
            MaintenanceSchedule.Window warning = schedule.warning(now);
            if (warning != null) {
                String marker = config + "|" + warning.start();
                if (!marker.equals(settings.get("maintenance.lastWarning"))) {
                    int minutes = (int) Math.max(1, (Duration.between(now, warning.start()).getSeconds() + 59) / 60);
                    if (services.broadcast("Wartungsarbeiten beginnen in " + minutes
                            + (minutes == 1 ? " Minute." : " Minuten.")) > 0) {
                        settings.set("maintenance.lastWarning", marker);
                    }
                }
            }
        } catch (RuntimeException e) {
            LOG.warn("Wartungsplan fehlgeschlagen: {}", e.getMessage(), e);
        }
    }
}
