package de.jadenk.nexonet.node;

import java.io.IOException;
import java.io.InputStream;
import java.util.Properties;

public final class Version {

    private static final String VERSION;

    static {
        String version = "dev";
        try (InputStream in = Version.class.getResourceAsStream("/nexonet-version.properties")) {
            if (in != null) {
                Properties properties = new Properties();
                properties.load(in);
                version = properties.getProperty("version", version);
            }
        } catch (IOException ignored) {
            // keep "dev"
        }
        VERSION = version;
    }

    private Version() {
    }

    public static String get() {
        return VERSION;
    }
}
