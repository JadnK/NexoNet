package de.jadenk.nexonet.node.software;

import com.fasterxml.jackson.databind.JsonNode;
import de.jadenk.nexonet.node.util.Http;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Implementations of {@link SoftwareProvider} for the public download APIs. */
public final class Providers {

    private Providers() {
    }

    private static String enc(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    /** PaperMC "Fill" API (v3) – Paper, Folia and Velocity. */
    public static final class Fill implements SoftwareProvider {

        private static final String API = "https://fill.papermc.io/v3/projects/";
        private final SoftwareType type;
        private final String project;

        public Fill(SoftwareType type, String project) {
            this.type = type;
            this.project = project;
        }

        @Override
        public SoftwareType type() {
            return type;
        }

        @Override
        public List<VersionInfo> versions() throws IOException {
            JsonNode root = Http.getJson(API + project + "/versions");
            List<VersionInfo> result = new ArrayList<>();
            for (JsonNode entry : root.path("versions")) {
                JsonNode version = entry.path("version");
                String id = version.path("id").asText();
                if (entry.path("builds").isEmpty()) {
                    continue;
                }
                boolean stable = !id.matches(".*(pre|rc|SNAPSHOT|alpha|beta).*");
                JsonNode java = version.path("java").path("version").path("minimum");
                result.add(new VersionInfo(id, stable, java.isInt() ? java.asInt() : null));
            }
            return result;
        }

        @Override
        public List<BuildInfo> builds(String version) throws IOException {
            JsonNode root = Http.getJson(API + project + "/versions/" + enc(version) + "/builds");
            List<BuildInfo> result = new ArrayList<>();
            for (JsonNode build : root) {
                long time = 0;
                try {
                    time = Instant.parse(build.path("time").asText()).toEpochMilli();
                } catch (RuntimeException ignored) {
                    // unknown format
                }
                result.add(new BuildInfo(build.path("id").asText(), time, build.path("channel").asText("STABLE")));
            }
            return result;
        }

        @Override
        public Download resolve(String version, String build) throws IOException {
            String path = build == null || build.isBlank() || build.equals("latest") ? "latest" : enc(build);
            JsonNode node = Http.getJson(API + project + "/versions/" + enc(version) + "/builds/" + path);
            JsonNode file = node.path("downloads").path("server:default");
            if (file.isMissingNode()) {
                throw new IOException("Kein Download für " + project + " " + version + " (" + build + ")");
            }
            Integer javaMin = null;
            try {
                JsonNode versionInfo = Http.getJson(API + project + "/versions/" + enc(version));
                JsonNode min = versionInfo.path("version").path("java").path("version").path("minimum");
                javaMin = min.isInt() ? min.asInt() : null;
            } catch (IOException ignored) {
                // optional
            }
            if (javaMin == null && type != SoftwareType.VELOCITY) {
                javaMin = SoftwareProvider.javaFor(version);
            }
            return new Download(file.path("url").asText(), file.path("name").asText(project + ".jar"),
                    "SHA-256", file.path("checksums").path("sha256").asText(null),
                    node.path("id").asText(), javaMin);
        }
    }

    /** Purpur API (v2). */
    public static final class Purpur implements SoftwareProvider {

        private static final String API = "https://api.purpurmc.org/v2/purpur/";

        @Override
        public SoftwareType type() {
            return SoftwareType.PURPUR;
        }

        @Override
        public List<VersionInfo> versions() throws IOException {
            JsonNode root = Http.getJson(API);
            List<VersionInfo> result = new ArrayList<>();
            for (JsonNode version : root.path("versions")) {
                String id = version.asText();
                result.add(new VersionInfo(id, !id.contains("pre") && !id.contains("rc"), SoftwareProvider.javaFor(id)));
            }
            Collections.reverse(result);
            return result;
        }

        @Override
        public List<BuildInfo> builds(String version) throws IOException {
            JsonNode root = Http.getJson(API + enc(version));
            List<BuildInfo> result = new ArrayList<>();
            for (JsonNode build : root.path("builds").path("all")) {
                result.add(new BuildInfo(build.asText(), 0, "STABLE"));
            }
            Collections.reverse(result);
            return result;
        }

        @Override
        public Download resolve(String version, String build) throws IOException {
            String path = build == null || build.isBlank() ? "latest" : enc(build);
            JsonNode node = Http.getJson(API + enc(version) + "/" + path);
            String id = node.path("build").asText();
            if (id.isEmpty()) {
                throw new IOException("Purpur-Build nicht gefunden: " + version + " " + build);
            }
            return new Download(API + enc(version) + "/" + enc(id) + "/download", "purpur-" + version + "-" + id + ".jar",
                    "MD5", node.path("md5").asText(null), id, SoftwareProvider.javaFor(version));
        }
    }

    /** BungeeCord – only the newest release is published as a direct download. */
    public static final class BungeeCord implements SoftwareProvider {

        private static final String URL = "https://github.com/SpigotMC/BungeeCord/releases/latest/download/BungeeCord.jar";

        @Override
        public SoftwareType type() {
            return SoftwareType.BUNGEECORD;
        }

        @Override
        public List<VersionInfo> versions() {
            return List.of(new VersionInfo("latest", true, 17));
        }

        @Override
        public List<BuildInfo> builds(String version) {
            return List.of(new BuildInfo("latest", System.currentTimeMillis(), "STABLE"));
        }

        @Override
        public Download resolve(String version, String build) {
            // One build per day, so "latest" picks up new releases without downloading on every start.
            String day = LocalDate.now(ZoneOffset.UTC).format(DateTimeFormatter.BASIC_ISO_DATE);
            return new Download(URL, "BungeeCord.jar", null, null, "latest".equals(build) || build == null ? day : build, 17);
        }
    }

    /** Fabric server launcher from meta.fabricmc.net. */
    public static final class Fabric implements SoftwareProvider {

        private static final String META = "https://meta.fabricmc.net/v2/versions/";

        @Override
        public SoftwareType type() {
            return SoftwareType.FABRIC;
        }

        @Override
        public List<VersionInfo> versions() throws IOException {
            List<VersionInfo> result = new ArrayList<>();
            for (JsonNode node : Http.getJson(META + "game")) {
                String id = node.path("version").asText();
                result.add(new VersionInfo(id, node.path("stable").asBoolean(), SoftwareProvider.javaFor(id)));
            }
            return result;
        }

        @Override
        public List<BuildInfo> builds(String version) throws IOException {
            List<BuildInfo> result = new ArrayList<>();
            for (JsonNode node : Http.getJson(META + "loader")) {
                result.add(new BuildInfo(node.path("version").asText(), 0,
                        node.path("stable").asBoolean() ? "STABLE" : "BETA"));
            }
            return result;
        }

        @Override
        public Download resolve(String version, String build) throws IOException {
            String loader = build;
            if (loader == null || loader.isBlank() || loader.equals("latest")) {
                loader = firstStable(Http.getJson(META + "loader"));
            }
            String installer = firstStable(Http.getJson(META + "installer"));
            String url = META + "loader/" + enc(version) + "/" + enc(loader) + "/" + enc(installer) + "/server/jar";
            return new Download(url, "fabric-server-" + version + "-" + loader + ".jar", null, null, loader,
                    SoftwareProvider.javaFor(version));
        }

        private static String firstStable(JsonNode list) throws IOException {
            for (JsonNode node : list) {
                if (node.path("stable").asBoolean()) {
                    return node.path("version").asText();
                }
            }
            if (list.size() > 0) {
                return list.get(0).path("version").asText();
            }
            throw new IOException("Keine Fabric-Version gefunden");
        }
    }

    /**
     * Spigot cannot be downloaded legally as a binary; it is built locally with BuildTools.
     * Version list is borrowed from Paper (release versions only).
     */
    public static final class Spigot implements SoftwareProvider {

        public static final String BUILD_TOOLS_URL = "https://github.com/SpigotMC/BuildTools/releases/latest/download/BuildTools.jar";
        private final Fill paper = new Fill(SoftwareType.PAPER, "paper");

        @Override
        public SoftwareType type() {
            return SoftwareType.SPIGOT;
        }

        @Override
        public List<VersionInfo> versions() throws IOException {
            List<VersionInfo> result = new ArrayList<>();
            for (VersionInfo info : paper.versions()) {
                if (info.stable()) {
                    result.add(info);
                }
            }
            return result;
        }

        @Override
        public List<BuildInfo> builds(String version) {
            return List.of(new BuildInfo("buildtools", 0, "STABLE"));
        }

        @Override
        public Download resolve(String version, String build) {
            return new Download(null, "spigot-" + version + ".jar", null, null, "buildtools",
                    SoftwareProvider.javaFor(version));
        }
    }
}
