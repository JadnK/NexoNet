package de.jadenk.nexonet.node.scheduler;

import de.jadenk.nexonet.node.service.ServiceInfo;
import de.jadenk.nexonet.node.service.ServiceManager;
import de.jadenk.nexonet.node.service.ServiceState;
import de.jadenk.nexonet.node.task.ServiceTask;
import de.jadenk.nexonet.node.task.TaskService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Keeps every task at its minimum service count, starts more services when the running ones
 * fill up and stops surplus services that stayed empty.
 */
public final class AutoScaler {

    private static final Logger LOG = LoggerFactory.getLogger(AutoScaler.class);

    private final TaskService tasks;
    private final ServiceManager services;
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "nexonet-autoscaler");
        thread.setDaemon(true);
        return thread;
    });
    private final Map<String, Long> lastError = new ConcurrentHashMap<>();
    private volatile boolean paused;
    private long ticks;

    public AutoScaler(TaskService tasks, ServiceManager services) {
        this.tasks = tasks;
        this.services = services;
    }

    public void start() {
        scheduler.scheduleWithFixedDelay(this::tick, 4, 3, TimeUnit.SECONDS);
    }

    public void stop() {
        scheduler.shutdownNow();
    }

    public void setPaused(boolean paused) {
        this.paused = paused;
    }

    public boolean paused() {
        return paused;
    }

    private void tick() {
        try {
            ticks++;
            if (ticks % 2 == 0) {
                services.refreshProxies();
            }
            if (paused) {
                return;
            }
            for (ServiceTask task : tasks.list()) {
                if (!task.enabled || services.backedOff(task.name)) {
                    continue;
                }
                handle(task);
            }
        } catch (RuntimeException e) {
            LOG.warn("Auto-Scaler: {}", e.getMessage(), e);
        }
    }

    private void handle(ServiceTask task) {
        List<ServiceInfo> alive = services.byTask(task.name);
        int max = task.maxOnline == -1 ? Integer.MAX_VALUE : task.maxOnline;
        long now = System.currentTimeMillis();

        // Static servers stopped by hand count as online – they wait for a manual start.
        int held = task.staticServices ? services.heldCount(task.name) : 0;
        if (alive.size() + held < task.minOnline) {
            start(task, "Mindestanzahl");
            return;
        }
        if (!task.autoScale.enabled) {
            services.setTaskStatus(task.name, null);
            return;
        }
        List<ServiceInfo> running = alive.stream().filter(s -> s.state == ServiceState.RUNNING).toList();
        boolean booting = alive.stream().anyMatch(s -> s.state == ServiceState.PREPARING || s.state == ServiceState.STARTING);
        if (!running.isEmpty() && !booting && alive.size() < max) {
            boolean allFull = running.stream().allMatch(s ->
                    s.maxPlayers > 0 && s.onlinePlayers * 100 >= task.autoScale.playerThreshold * s.maxPlayers);
            if (allFull) {
                start(task, "Auto-Scale (" + task.autoScale.playerThreshold + " % voll)");
                return;
            }
        }
        if (task.autoScale.idleStopSeconds > 0 && alive.size() > task.minOnline && !task.staticServices) {
            long idle = task.autoScale.idleStopSeconds * 1000L;
            running.stream()
                    .filter(s -> s.onlinePlayers == 0)
                    .filter(s -> now - s.lastPlayerSeen > idle && now - s.startedAt > idle)
                    .max(Comparator.comparing(s -> s.name))
                    .ifPresent(s -> {
                        try {
                            LOG.info("Stoppe {} (seit {} s leer)", s.name, task.autoScale.idleStopSeconds);
                            services.stop(s.name);
                        } catch (IOException e) {
                            LOG.debug("Idle-Stop von {} fehlgeschlagen: {}", s.name, e.getMessage());
                        }
                    });
        }
    }

    private void start(ServiceTask task, String reason) {
        try {
            ServiceInfo info = services.start(task);
            services.setTaskStatus(task.name, null);
            LOG.info("{}: {} gestartet", reason, info.name);
        } catch (IOException e) {
            services.setTaskStatus(task.name, e.getMessage());
            Long last = lastError.get(task.name);
            if (last == null || System.currentTimeMillis() - last > 60_000) {
                lastError.put(task.name, System.currentTimeMillis());
                LOG.warn("{} kann nicht gestartet werden: {}", task.name, e.getMessage());
            }
        }
    }
}
