package de.jadenk.nexonet.node;

import de.jadenk.nexonet.node.service.PlatformConfigurer;
import de.jadenk.nexonet.node.service.ServiceSpec;
import de.jadenk.nexonet.node.task.Environment;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlatformConfigurerTest {

    @TempDir
    Path dir;

    private static ServiceSpec spec(Environment environment, String proxyType) {
        ServiceSpec spec = new ServiceSpec();
        spec.name = "Lobby-1";
        spec.task = "Lobby";
        spec.environment = environment;
        spec.version = "1.21.4";
        spec.maxPlayers = 40;
        spec.proxyType = proxyType;
        spec.forwardingSecret = "s3cret";
        spec.eulaAccepted = true;
        return spec;
    }

    @Test
    void backendBindsInternallyWithVelocityForwarding() throws IOException {
        PlatformConfigurer.configure(spec(Environment.PAPER, "VELOCITY"), dir, "127.0.0.1", 40001, line -> { });
        String properties = Files.readString(dir.resolve("server.properties"));
        assertTrue(properties.contains("server-ip=127.0.0.1"));
        assertTrue(properties.contains("server-port=40001"));
        assertTrue(properties.contains("online-mode=false"));
        String paper = Files.readString(dir.resolve("config/paper-global.yml"));
        assertTrue(paper.contains("secret: s3cret"));
        assertTrue(paper.contains("enabled: true"));
        assertTrue(Files.readString(dir.resolve("eula.txt")).contains("eula=true"));
    }

    @Test
    void whitelistIsOffUnlessTheTaskEnablesIt() throws IOException {
        Files.writeString(dir.resolve("server.properties"), "white-list=true\nenforce-whitelist=true\n");
        PlatformConfigurer.configure(spec(Environment.PAPER, "VELOCITY"), dir, "127.0.0.1", 40003, line -> { });
        String properties = Files.readString(dir.resolve("server.properties"));
        assertTrue(properties.contains("white-list=false"));
        assertTrue(properties.contains("enforce-whitelist=false"));

        ServiceSpec withWhitelist = spec(Environment.PAPER, "VELOCITY");
        withWhitelist.whitelist = true;
        PlatformConfigurer.configure(withWhitelist, dir, "127.0.0.1", 40003, line -> { });
        assertTrue(Files.readString(dir.resolve("server.properties")).contains("white-list=true"));
    }

    @Test
    void staticServerKeepsItsOwnWhitelist() throws IOException {
        Files.writeString(dir.resolve("server.properties"), "white-list=true\nenforce-whitelist=true\n");
        PlatformConfigurer.configure(spec(Environment.PAPER, "VELOCITY"), dir, "127.0.0.1", 40004, line -> { }, true);
        String properties = Files.readString(dir.resolve("server.properties"));
        assertTrue(properties.contains("white-list=true"));
        assertTrue(properties.contains("server-port=40004"));
    }

    @Test
    void existingPropertiesAreKept() throws IOException {
        Files.writeString(dir.resolve("server.properties"), "# comment\nmotd=Hallo\nserver-port=25565\n");
        PlatformConfigurer.configure(spec(Environment.PAPER, "VELOCITY"), dir, "10.0.0.5", 40002, line -> { });
        String properties = Files.readString(dir.resolve("server.properties"));
        assertTrue(properties.contains("motd=Hallo"));
        assertTrue(properties.contains("server-port=40002"));
        assertFalse(properties.contains("server-port=25565"));
    }

    @Test
    void velocityGetsModernForwarding() throws IOException {
        PlatformConfigurer.configure(spec(Environment.VELOCITY, "VELOCITY"), dir, "0.0.0.0", 25565, line -> { });
        String toml = Files.readString(dir.resolve("velocity.toml"));
        assertTrue(toml.contains("bind = \"0.0.0.0:25565\""));
        assertTrue(toml.contains("player-info-forwarding-mode = \"modern\""));
        assertTrue(Files.readString(dir.resolve("forwarding.secret")).equals("s3cret"));
    }

    @Test
    void bungeeGetsPlaceholderFallback() throws IOException {
        PlatformConfigurer.configure(spec(Environment.BUNGEECORD, "BUNGEECORD"), dir, "0.0.0.0", 25577, line -> { });
        String config = Files.readString(dir.resolve("config.yml"));
        assertTrue(config.contains("ip_forward: true"));
        assertTrue(config.contains("nexonet-fallback"));
        assertTrue(config.contains("host: 0.0.0.0:25577"));
    }
}
