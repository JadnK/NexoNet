package de.jadenk.nexonet.node.marketplace;

import java.io.IOException;
import java.util.List;

/** A plugin repository the panel can search and install from. */
public interface PluginSource {

    record Project(String source, String id, String slug, String name, String summary, String author, long downloads,
                   String iconUrl, String url, List<String> platforms, List<String> gameVersions,
                   boolean downloadable, String note, long updated) {
    }

    record ProjectVersion(String id, String name, String version, List<String> gameVersions, List<String> platforms,
                          String fileName, String downloadUrl, String hashAlgorithm, String hash, long size,
                          long published, String channel) {
    }

    record SearchResult(List<Project> projects, long total) {
    }

    String id();

    String displayName();

    /** @param platform {@code paper}, {@code velocity}, {@code bungeecord} or {@code fabric} */
    SearchResult search(String query, String platform, int page) throws IOException;

    List<ProjectVersion> versions(String projectId, String platform) throws IOException;
}
