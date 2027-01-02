package de.jadenk.nexonet.node.netdb;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** Runs the docker command line. NexoNet never talks to the Docker socket directly. */
public final class Docker {

    public record Result(int code, String output) {
        public boolean ok() {
            return code == 0;
        }
    }

    private Docker() {
    }

    static Result run(Duration timeout, String... args) {
        List<String> command = new ArrayList<>();
        command.add("docker");
        command.addAll(List.of(args));
        try {
            Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
            process.getOutputStream().close();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            Thread reader = new Thread(() -> {
                try (InputStream in = process.getInputStream()) {
                    in.transferTo(out);
                } catch (IOException ignored) {
                    // process ended
                }
            }, "docker-output");
            reader.setDaemon(true);
            reader.start();
            if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
                process.destroyForcibly();
                return new Result(-1, "Zeitüberschreitung nach " + timeout.toSeconds() + " s");
            }
            reader.join(2000);
            return new Result(process.exitValue(), out.toString(StandardCharsets.UTF_8).trim());
        } catch (IOException e) {
            return new Result(-1, "docker nicht gefunden");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Result(-1, "abgebrochen");
        }
    }

    /**
     * Runs docker with stdin read from {@code input} and stdout written to {@code output} (either may be null), for
     * database dumps that do not fit in memory. The result carries what was written to stderr.
     */
    static Result runFiles(Duration timeout, java.nio.file.Path input, java.nio.file.Path output, String... args) {
        List<String> command = new ArrayList<>();
        command.add("docker");
        command.addAll(List.of(args));
        try {
            ProcessBuilder builder = new ProcessBuilder(command);
            if (input != null) {
                builder.redirectInput(input.toFile());
            }
            if (output != null) {
                builder.redirectOutput(output.toFile());
            } else {
                builder.redirectOutput(ProcessBuilder.Redirect.DISCARD);
            }
            Process process = builder.start();
            if (input == null) {
                process.getOutputStream().close();
            }
            ByteArrayOutputStream err = new ByteArrayOutputStream();
            Thread reader = new Thread(() -> {
                try (InputStream in = process.getErrorStream()) {
                    in.transferTo(err);
                } catch (IOException ignored) {
                    // process ended
                }
            }, "docker-errors");
            reader.setDaemon(true);
            reader.start();
            if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
                process.destroyForcibly();
                return new Result(-1, "Zeitüberschreitung nach " + timeout.toSeconds() + " s");
            }
            reader.join(2000);
            return new Result(process.exitValue(), err.toString(StandardCharsets.UTF_8).trim());
        } catch (IOException e) {
            return new Result(-1, "docker nicht gefunden");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Result(-1, "abgebrochen");
        }
    }

    /** Docker server version, or the reason Docker cannot be used. */
    static Result version() {
        Result result = run(Duration.ofSeconds(15), "version", "--format", "{{.Server.Version}}");
        if (!result.ok()) {
            String reason = result.output();
            if (reason.contains("permission denied")) {
                reason = "keine Rechte für Docker – auf dem Server: sudo usermod -aG docker nexonet && sudo systemctl restart nexonet";
            } else if (reason.contains("Cannot connect") || reason.contains("failed to connect")) {
                reason = "Docker läuft nicht";
            }
            return new Result(result.code(), reason.lines().findFirst().orElse("Docker nicht erreichbar"));
        }
        return result;
    }

    /** "running", "exited", … or null if the container does not exist. */
    static String state(String container) {
        Result result = run(Duration.ofSeconds(15), "inspect", "-f", "{{.State.Status}}", container);
        return result.ok() ? result.output() : null;
    }
}
