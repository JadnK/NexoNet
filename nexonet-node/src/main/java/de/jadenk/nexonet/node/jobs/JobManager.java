package de.jadenk.nexonet.node.jobs;

import de.jadenk.nexonet.node.util.Threads;
import de.jadenk.nexonet.node.events.EventBus;
import de.jadenk.nexonet.node.util.RingBuffer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Long-running background work started from the panel (downloads, BuildTools, plugin installs).
 * Progress is pushed live to the panel through the {@link EventBus}.
 */
public final class JobManager {

    private static final Logger LOG = LoggerFactory.getLogger(JobManager.class);

    public enum State { RUNNING, DONE, FAILED }

    public interface Reporter {
        Reporter NONE = new Reporter() {
            @Override
            public void log(String line) {
            }

            @Override
            public void progress(double fraction, String message) {
            }
        };

        void log(String line);

        /** {@code fraction} between 0 and 1, or negative when unknown. */
        void progress(double fraction, String message);
    }

    @FunctionalInterface
    public interface Work {
        void run(Reporter reporter) throws Exception;
    }

    public static final class Job {
        public final String id;
        public final String title;
        public final String owner;
        public final long createdAt;
        public volatile State state = State.RUNNING;
        public volatile double progress = -1;
        public volatile String message = "";
        public volatile Long finishedAt;
        private final RingBuffer<String> log = new RingBuffer<>(400);

        Job(String id, String title, String owner) {
            this.id = id;
            this.title = title;
            this.owner = owner;
            this.createdAt = System.currentTimeMillis();
        }

        public List<String> getLog() {
            return log.tail(400);
        }
    }

    private final EventBus events;
    private final Map<String, Job> jobs = new ConcurrentHashMap<>();
    private final Map<String, Long> lastPublish = new ConcurrentHashMap<>();
    private final ExecutorService executor = Threads.pool("nexonet-job");
    private final AtomicLong counter = new AtomicLong();

    public JobManager(EventBus events) {
        this.events = events;
    }

    public Job submit(String title, String owner, Work work) {
        Job job = new Job(Long.toString(System.currentTimeMillis(), 36) + "-" + counter.incrementAndGet(), title, owner);
        jobs.put(job.id, job);
        trim();
        publish(job, true);
        executor.submit(() -> {
            Reporter reporter = new Reporter() {
                @Override
                public void log(String line) {
                    job.log.add(line);
                    publish(job, false);
                }

                @Override
                public void progress(double fraction, String message) {
                    job.progress = fraction;
                    if (message != null) {
                        job.message = message;
                    }
                    publish(job, false);
                }
            };
            try {
                work.run(reporter);
                job.state = State.DONE;
                job.progress = 1;
                if (job.message.isEmpty()) {
                    job.message = "Fertig";
                }
            } catch (Exception e) {
                job.state = State.FAILED;
                job.message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                job.log.add("Fehler: " + job.message);
                LOG.warn("Job '{}' failed: {}", title, job.message);
            } finally {
                job.finishedAt = System.currentTimeMillis();
                publish(job, true);
            }
        });
        return job;
    }

    private void publish(Job job, boolean force) {
        long now = System.currentTimeMillis();
        Long last = lastPublish.get(job.id);
        if (!force && last != null && now - last < 250) {
            return;
        }
        lastPublish.put(job.id, now);
        events.publish(EventBus.JOBS, job);
    }

    private void trim() {
        if (jobs.size() <= 60) {
            return;
        }
        jobs.values().stream()
                .filter(j -> j.state != State.RUNNING)
                .sorted(Comparator.comparingLong(j -> j.createdAt))
                .limit(jobs.size() - 50L)
                .forEach(j -> {
                    jobs.remove(j.id);
                    lastPublish.remove(j.id);
                });
    }

    public List<Job> list() {
        List<Job> list = new ArrayList<>(jobs.values());
        list.sort(Comparator.comparingLong((Job j) -> j.createdAt).reversed());
        return list;
    }

    public Optional<Job> find(String id) {
        return Optional.ofNullable(jobs.get(id));
    }

    public void shutdown() {
        executor.shutdownNow();
    }
}
