package de.jadenk.nexonet.node.service;

import de.jadenk.nexonet.node.config.NodeConfig;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class ServiceProcessesTest {
    @TempDir Path temp;

    /** A stand-in for a Minecraft server that kept running: waits until it is stopped. */
    public static final class FakeServer {
        public static void main(String[] args) throws InterruptedException {
            Thread.sleep(TimeUnit.MINUTES.toMillis(5));
        }
    }

    private Process launch(String service, Path home) throws Exception {
        String java = ProcessHandle.current().info().command().orElse("java");
        return new ProcessBuilder(java, "-Dnexonet.service=" + service, "-Dnexonet.home=" + home.toAbsolutePath().normalize(),
                "-cp", System.getProperty("java.class.path"), FakeServer.class.getName())
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .start();
    }

    private static void waitFor(java.util.function.BooleanSupplier condition) throws InterruptedException {
        long until = System.currentTimeMillis() + 10_000;
        while (!condition.getAsBoolean() && System.currentTimeMillis() < until) Thread.sleep(50);
    }

    @Test
    void recognisesOnlyServersOfThisInstallation() {
        Path home = Path.of("/opt/nexonet");
        var processes = new ServiceProcesses(home, "nexonet-mc");
        String java = "/usr/lib/jvm/java-25/bin/java";
        assertEquals("OneBlock-1", processes.match(java,
                List.of("-Xmx2G", "-Dnexonet.service=OneBlock-1", "-Dnexonet.home=/opt/nexonet", "-jar", "/opt/nexonet/software/paper.jar")).orElseThrow());
        // started by an older version: no home marker, but the jar lies in our data directory
        assertEquals("OneBlock-1", processes.match(java,
                List.of("-Dnexonet.service=OneBlock-1", "-jar", "/opt/nexonet/software/paper/26.2/135/paper-26.2-135.jar")).orElseThrow());
        // another installation on the same machine
        assertTrue(processes.match(java, List.of("-Dnexonet.service=Lobby-1", "-Dnexonet.home=/srv/other")).isEmpty());
        assertTrue(processes.match(java, List.of("-Dnexonet.service=Lobby-1", "-jar", "/srv/other/software/paper.jar")).isEmpty());
        // the sudo wrapper is not the server
        assertTrue(processes.match("/usr/bin/sudo", List.of("-n", "-u", "nexonet-mc", "--", java,
                "-Dnexonet.service=Lobby-1", "-Dnexonet.home=/opt/nexonet")).isEmpty());
        assertTrue(processes.match(java, List.of("-jar", "/opt/nexonet/software/paper.jar")).isEmpty());
        // from a plain command line, where the system gives no argument list
        assertEquals("OneBlock-1", processes.match(java + " -Dnexonet.service=OneBlock-1 -jar /opt/nexonet/software/paper.jar nogui").orElseThrow());
        assertTrue(processes.match("/usr/bin/sudo -n -u x -- java -Dnexonet.service=A -jar /opt/nexonet/x.jar").isEmpty());
    }

    @Test
    void findsAndEndsARunningServerOfThisInstallationOnly() throws Exception {
        Path home = temp.resolve("home");
        Path other = temp.resolve("other");
        Process ours = launch("Orphan-1", home);
        Process theirs = launch("Orphan-1", other);
        try {
            var processes = new ServiceProcesses(home, null);
            waitFor(() -> processes.all().stream().anyMatch(f -> f.pid() == ours.pid()));
            List<ServiceProcesses.Found> found = processes.all();
            assertEquals(1, found.size(), found.toString());
            assertEquals("Orphan-1", found.get(0).service());
            assertEquals(ours.pid(), found.get(0).pid());
            assertTrue(processes.end(found.get(0), 5));
            assertFalse(ours.isAlive());
            assertTrue(theirs.isAlive(), "another installation's server stays");
        } finally {
            ours.destroyForcibly();
            theirs.destroyForcibly();
        }
    }

    @Test
    void aStartingNodeEndsServersThatKeptRunningWithoutIt() throws Exception {
        Process orphan = launch("Survival-1", temp);
        try {
            var processes = new ServiceProcesses(temp, null);
            waitFor(() -> processes.all().stream().anyMatch(f -> f.pid() == orphan.pid()));
            var config = new NodeConfig();
            config.services.stopTimeoutSeconds = 5;
            var host = new LocalServiceHost("head", config, temp, null, null, null);
            try {
                assertFalse(orphan.isAlive(), "the node stops what runs without it before it starts anything");
                assertEquals(0, host.endStrays("Survival-1", 5));
            } finally {
                host.shutdown();
            }
        } finally {
            orphan.destroyForcibly();
        }
    }
}
