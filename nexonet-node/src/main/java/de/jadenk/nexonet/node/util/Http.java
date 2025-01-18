package de.jadenk.nexonet.node.util;

import com.fasterxml.jackson.databind.JsonNode;
import de.jadenk.nexonet.node.Version;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Map;

/** Small wrapper around {@link HttpClient} for JSON APIs and verified downloads. */
public final class Http {

    private static final HttpClient CLIENT = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NORMAL)
            .connectTimeout(Duration.ofSeconds(15))
            .build();

    private Http() {
    }

    public static HttpClient client() {
        return CLIENT;
    }

    public static String userAgent() {
        return "NexoNet/" + Version.get() + " (+https://github.com/JadnK/NexoNet)";
    }

    public static JsonNode getJson(String url) throws IOException {
        return getJson(url, Map.of());
    }

    public static JsonNode getJson(String url, Map<String, String> headers) throws IOException {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(30))
                .header("User-Agent", userAgent())
                .header("Accept", "application/json");
        headers.forEach(builder::header);
        try {
            HttpResponse<String> response = CLIENT.send(builder.GET().build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() / 100 != 2) {
                throw new IOException("HTTP " + response.statusCode() + " von " + URI.create(url).getHost());
            }
            return Json.tree(response.body());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Abgebrochen", e);
        }
    }

    public interface Progress {
        void update(long done, long total);
    }

    /**
     * Downloads {@code url} to {@code target}. When {@code algorithm} and {@code expectedHash} are
     * given the file is verified before it is moved into place.
     */
    public static void download(String url, Path target, String algorithm, String expectedHash,
                                Progress progress) throws IOException {
        Files.createDirectories(target.getParent());
        Path tmp = target.resolveSibling(target.getFileName() + ".part");
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofMinutes(10))
                .header("User-Agent", userAgent())
                .GET()
                .build();
        MessageDigest digest = null;
        if (algorithm != null && expectedHash != null && !expectedHash.isBlank()) {
            try {
                digest = MessageDigest.getInstance(algorithm);
            } catch (NoSuchAlgorithmException e) {
                throw new IOException("Unbekannter Hash-Algorithmus " + algorithm, e);
            }
        }
        try {
            HttpResponse<InputStream> response = CLIENT.send(request, HttpResponse.BodyHandlers.ofInputStream());
            if (response.statusCode() / 100 != 2) {
                response.body().close();
                throw new IOException("Download fehlgeschlagen: HTTP " + response.statusCode() + " (" + url + ")");
            }
            long total = response.headers().firstValueAsLong("Content-Length").orElse(-1);
            long done = 0;
            long lastReport = 0;
            try (InputStream in = response.body(); OutputStream out = Files.newOutputStream(tmp)) {
                byte[] buffer = new byte[128 * 1024];
                int read;
                while ((read = in.read(buffer)) != -1) {
                    out.write(buffer, 0, read);
                    if (digest != null) {
                        digest.update(buffer, 0, read);
                    }
                    done += read;
                    if (progress != null && done - lastReport > 512 * 1024) {
                        progress.update(done, total);
                        lastReport = done;
                    }
                }
            }
            if (progress != null) {
                progress.update(done, total);
            }
            if (digest != null) {
                String actual = HexFormat.of().formatHex(digest.digest());
                if (!actual.equalsIgnoreCase(expectedHash.trim())) {
                    Files.deleteIfExists(tmp);
                    throw new IOException("Prüfsumme stimmt nicht überein (" + algorithm + ")");
                }
            }
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        } catch (InterruptedException e) {
            Files.deleteIfExists(tmp);
            Thread.currentThread().interrupt();
            throw new IOException("Download abgebrochen", e);
        } catch (IOException e) {
            Files.deleteIfExists(tmp);
            throw e;
        }
    }
}
