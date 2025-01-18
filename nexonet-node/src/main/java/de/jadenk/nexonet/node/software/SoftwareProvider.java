package de.jadenk.nexonet.node.software;

import java.io.IOException;
import java.util.List;

/** Lists versions and builds of one kind of server software and resolves download URLs. */
public interface SoftwareProvider {

    record VersionInfo(String id, boolean stable, Integer javaMin) {
    }

    record BuildInfo(String id, long time, String channel) {
    }

    record Download(String url, String fileName, String hashAlgorithm, String hash, String build, Integer javaMin) {
    }

    SoftwareType type();

    /** Newest first. */
    List<VersionInfo> versions() throws IOException;

    /** Newest first. */
    List<BuildInfo> builds(String version) throws IOException;

    /** Resolves {@code build} ({@code latest} or a concrete id) to a download. */
    Download resolve(String version, String build) throws IOException;

    /** Minimum Java feature version for a Minecraft version, used when the API does not say. */
    static int javaFor(String minecraftVersion) {
        if (minecraftVersion == null) {
            return 21;
        }
        String[] parts = minecraftVersion.split("[.\\-]");
        try {
            int major = Integer.parseInt(parts[0]);
            if (major >= 26) {
                return 25;
            }
            int minor = parts.length > 1 ? Integer.parseInt(parts[1]) : 0;
            int patch = parts.length > 2 && parts[2].matches("\\d+") ? Integer.parseInt(parts[2]) : 0;
            if (minor > 20 || (minor == 20 && patch >= 5)) {
                return 21;
            }
            if (minor >= 18) {
                return 17;
            }
            if (minor == 17) {
                return 16;
            }
            return 8;
        } catch (NumberFormatException e) {
            return 21;
        }
    }
}
