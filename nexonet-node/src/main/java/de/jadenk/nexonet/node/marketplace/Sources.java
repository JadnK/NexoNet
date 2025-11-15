package de.jadenk.nexonet.node.marketplace;

import com.fasterxml.jackson.databind.JsonNode;
import de.jadenk.nexonet.node.util.Http;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Modrinth, Hangar (PaperMC) and SpigotMC (via the Spiget API). */
public final class Sources {

    static final int PAGE_SIZE = 20;

    private Sources() {
    }

    private static String enc(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8);
    }

    private static long time(String iso) {
        try {
            return Instant.parse(iso).toEpochMilli();
        } catch (RuntimeException e) {
            return 0;
        }
    }

    private static List<String> texts(JsonNode array) {
        List<String> list = new ArrayList<>();
        array.forEach(n -> list.add(n.asText()));
        return list;
    }

    /* ================================================================ Modrinth */

    public static final class Modrinth implements PluginSource {

        private static final String API = "https://api.modrinth.com/v2/";

        @Override
        public String id() {
            return "modrinth";
        }

        @Override
        public String displayName() {
            return "Modrinth";
        }

        private static List<String> loaders(String platform) {
            return switch (platform == null ? "paper" : platform) {
                case "velocity" -> List.of("velocity");
                case "bungeecord" -> List.of("bungeecord", "waterfall");
                case "fabric" -> List.of("fabric");
                default -> List.of("paper", "spigot", "bukkit", "purpur", "folia");
            };
        }

        @Override
        public SearchResult search(String query, String platform, int page) throws IOException {
            boolean fabric = "fabric".equals(platform);
            StringBuilder facets = new StringBuilder("[[\"project_type:").append(fabric ? "mod" : "plugin").append("\"],[");
            List<String> loaders = loaders(platform);
            for (int i = 0; i < loaders.size(); i++) {
                facets.append(i == 0 ? "" : ",").append("\"categories:").append(loaders.get(i)).append("\"");
            }
            facets.append("]");
            if (fabric) {
                facets.append(",[\"server_side:required\",\"server_side:optional\"]");
            }
            facets.append("]");
            String url = API + "search?query=" + enc(query) + "&limit=" + PAGE_SIZE + "&offset=" + (page * PAGE_SIZE)
                    + "&index=" + (query == null || query.isBlank() ? "downloads" : "relevance") + "&facets=" + enc(facets.toString());
            JsonNode root = Http.getJson(url);
            List<Project> projects = new ArrayList<>();
            for (JsonNode hit : root.path("hits")) {
                String slug = hit.path("slug").asText();
                projects.add(new Project(id(), hit.path("project_id").asText(), slug, hit.path("title").asText(),
                        hit.path("description").asText(), hit.path("author").asText(), hit.path("downloads").asLong(),
                        hit.path("icon_url").asText(null), "https://modrinth.com/" + (fabric ? "mod/" : "plugin/") + slug,
                        texts(hit.path("display_categories")), texts(hit.path("versions")), true, null,
                        time(hit.path("date_modified").asText())));
            }
            return new SearchResult(projects, root.path("total_hits").asLong(projects.size()));
        }

        @Override
        public List<ProjectVersion> versions(String projectId, String platform) throws IOException {
            if (!projectId.matches("[A-Za-z0-9_\\-]{1,64}")) {
                throw new IllegalArgumentException("Ungültige Projekt-ID");
            }
            StringBuilder loaders = new StringBuilder("[");
            List<String> list = loaders(platform);
            for (int i = 0; i < list.size(); i++) {
                loaders.append(i == 0 ? "" : ",").append('"').append(list.get(i)).append('"');
            }
            loaders.append("]");
            JsonNode root = Http.getJson(API + "project/" + projectId + "/version?loaders=" + enc(loaders.toString()));
            List<ProjectVersion> versions = new ArrayList<>();
            for (JsonNode version : root) {
                JsonNode file = null;
                for (JsonNode candidate : version.path("files")) {
                    if (file == null || candidate.path("primary").asBoolean()) {
                        file = candidate;
                    }
                }
                if (file == null) {
                    continue;
                }
                versions.add(new ProjectVersion(version.path("id").asText(), version.path("name").asText(),
                        version.path("version_number").asText(), texts(version.path("game_versions")),
                        texts(version.path("loaders")), file.path("filename").asText(), file.path("url").asText(),
                        "SHA-512", file.path("hashes").path("sha512").asText(null), file.path("size").asLong(),
                        time(version.path("date_published").asText()), version.path("version_type").asText("release")));
                if (versions.size() >= 30) {
                    break;
                }
            }
            return versions;
        }
    }

    /* ================================================================ Hangar */

    public static final class Hangar implements PluginSource {

        private static final String API = "https://hangar.papermc.io/api/v1/";

        @Override
        public String id() {
            return "hangar";
        }

        @Override
        public String displayName() {
            return "Hangar (PaperMC)";
        }

        private static String platform(String platform) {
            return switch (platform == null ? "paper" : platform) {
                case "velocity" -> "VELOCITY";
                case "bungeecord" -> "WATERFALL";
                default -> "PAPER";
            };
        }

        @Override
        public SearchResult search(String query, String platform, int page) throws IOException {
            if ("fabric".equals(platform)) {
                return new SearchResult(List.of(), 0);
            }
            String url = API + "projects?limit=" + PAGE_SIZE + "&offset=" + (page * PAGE_SIZE) + "&sort=-downloads"
                    + "&platform=" + platform(platform) + (query == null || query.isBlank() ? "" : "&q=" + enc(query));
            JsonNode root = Http.getJson(url);
            List<Project> projects = new ArrayList<>();
            for (JsonNode project : root.path("result")) {
                String owner = project.path("namespace").path("owner").asText();
                String slug = project.path("namespace").path("slug").asText();
                List<String> platforms = new ArrayList<>();
                List<String> versions = new ArrayList<>();
                project.path("supportedPlatforms").properties().forEach(entry -> {
                    platforms.add(entry.getKey().toLowerCase(Locale.ROOT));
                    entry.getValue().forEach(v -> versions.add(v.asText()));
                });
                projects.add(new Project(id(), slug, slug, project.path("name").asText(), project.path("description").asText(),
                        owner, project.path("stats").path("downloads").asLong(), project.path("avatarUrl").asText(null),
                        "https://hangar.papermc.io/" + owner + "/" + slug, platforms, versions, true, null,
                        time(project.path("lastUpdated").asText())));
            }
            return new SearchResult(projects, root.path("pagination").path("count").asLong(projects.size()));
        }

        @Override
        public List<ProjectVersion> versions(String projectId, String platform) throws IOException {
            if (!projectId.matches("[A-Za-z0-9_.\\-]{1,64}")) {
                throw new IllegalArgumentException("Ungültige Projekt-ID");
            }
            String hangarPlatform = platform(platform);
            JsonNode root = Http.getJson(API + "projects/" + enc(projectId) + "/versions?limit=25&offset=0&platform=" + hangarPlatform);
            List<ProjectVersion> versions = new ArrayList<>();
            for (JsonNode version : root.path("result")) {
                JsonNode download = version.path("downloads").path(hangarPlatform);
                if (download.isMissingNode()) {
                    continue;
                }
                String url = download.path("downloadUrl").asText(null);
                if (url == null || url.isBlank() || "null".equals(url)) {
                    url = download.path("externalUrl").asText(null);
                }
                if (url == null || url.isBlank() || "null".equals(url)) {
                    continue;
                }
                JsonNode file = download.path("fileInfo");
                versions.add(new ProjectVersion(version.path("name").asText(), version.path("name").asText(),
                        version.path("name").asText(), texts(version.path("platformDependencies").path(hangarPlatform)),
                        List.of(hangarPlatform.toLowerCase(Locale.ROOT)),
                        file.path("name").asText(projectId + "-" + version.path("name").asText() + ".jar"), url,
                        file.has("sha256Hash") ? "SHA-256" : null, file.path("sha256Hash").asText(null),
                        file.path("sizeBytes").asLong(), time(version.path("createdAt").asText()),
                        version.path("channel").path("name").asText("Release")));
            }
            return versions;
        }
    }

    /* ================================================================ SpigotMC via Spiget */

    public static final class Spiget implements PluginSource {

        private static final String API = "https://api.spiget.org/v2/";

        @Override
        public String id() {
            return "spigotmc";
        }

        @Override
        public String displayName() {
            return "SpigotMC";
        }

        @Override
        public SearchResult search(String query, String platform, int page) throws IOException {
            if ("fabric".equals(platform)) {
                return new SearchResult(List.of(), 0);
            }
            String fields = "id,name,tag,downloads,icon,external,premium,file,updateDate,testedVersions,rating";
            String url;
            if (query == null || query.isBlank()) {
                // Category 4 = "Spigot" plugins, 2 = "Bungee - Spigot"
                String category = "bungeecord".equals(platform) || "velocity".equals(platform) ? "2" : "4";
                url = API + "categories/" + category + "/resources?size=" + PAGE_SIZE + "&page=" + (page + 1)
                        + "&sort=-downloads&fields=" + fields;
            } else {
                url = API + "search/resources/" + enc(query.trim()).replace("+", "%20") + "?field=name&size=" + PAGE_SIZE
                        + "&page=" + (page + 1) + "&sort=-downloads&fields=" + fields;
            }
            JsonNode root;
            try {
                root = Http.getJson(url);
            } catch (IOException e) {
                if (e.getMessage() != null && e.getMessage().contains("404")) {
                    return new SearchResult(List.of(), 0);
                }
                throw e;
            }
            List<Project> projects = new ArrayList<>();
            for (JsonNode resource : root) {
                boolean premium = resource.path("premium").asBoolean(false);
                boolean external = resource.path("external").asBoolean(false);
                String icon = null;
                String iconData = resource.path("icon").path("data").asText("");
                if (!iconData.isBlank()) {
                    icon = "data:image/png;base64," + iconData;
                } else if (!resource.path("icon").path("url").asText("").isBlank()) {
                    icon = "https://www.spigotmc.org/" + resource.path("icon").path("url").asText();
                }
                String id = resource.path("id").asText();
                String note = premium ? "Premium – nur auf SpigotMC kaufbar" : external ? "Externer Download – NexoNet versucht ihn, prüft aber, ob es eine Jar ist" : null;
                projects.add(new Project(id(), id, id, resource.path("name").asText(), resource.path("tag").asText(),
                        "SpigotMC", resource.path("downloads").asLong(), icon,
                        "https://www.spigotmc.org/resources/" + id + "/", List.of("spigot"),
                        texts(resource.path("testedVersions")), !premium, note,
                        resource.path("updateDate").asLong() * 1000));
            }
            return new SearchResult(projects, projects.size() < PAGE_SIZE ? (long) page * PAGE_SIZE + projects.size() : -1);
        }

        @Override
        public List<ProjectVersion> versions(String projectId, String platform) throws IOException {
            if (!projectId.matches("\\d{1,9}")) {
                throw new IllegalArgumentException("Ungültige Ressourcen-ID");
            }
            JsonNode resource = Http.getJson(API + "resources/" + projectId + "?fields=id,name,premium,external,file,testedVersions");
            if (resource.path("premium").asBoolean(false)) {
                return List.of();
            }
            JsonNode latest = Http.getJson(API + "resources/" + projectId + "/versions/latest");
            String name = resource.path("name").asText("plugin").replaceAll("[^A-Za-z0-9._\\-]", "");
            String version = latest.path("name").asText("latest");
            return List.of(new ProjectVersion("latest", version, version, texts(resource.path("testedVersions")),
                    List.of("spigot"), (name.isBlank() ? "plugin-" + projectId : name) + ".jar",
                    API + "resources/" + projectId + "/download", null, null, 0,
                    latest.path("releaseDate").asLong() * 1000, "Release"));
        }
    }
}
