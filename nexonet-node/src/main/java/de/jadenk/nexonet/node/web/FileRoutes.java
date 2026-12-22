package de.jadenk.nexonet.node.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.jadenk.nexonet.node.audit.AuditLog;
import de.jadenk.nexonet.node.auth.AccessContext;
import de.jadenk.nexonet.node.marketplace.MarketplaceService;
import de.jadenk.nexonet.node.service.PluginInspector;
import de.jadenk.nexonet.node.util.Json;
import de.jadenk.nexonet.node.util.SafeFs;
import io.javalin.Javalin;
import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import io.javalin.http.UploadedFile;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * File manager and plugin endpoints, shared by templates and services. Writing a .jar anywhere
 * needs the separate plugin permission, because a plugin is code that runs on the server.
 */
final class FileRoutes {

    static final long MAX_REMOTE_FILE = 96L * 1024 * 1024;

    enum Mode { READ, WRITE, PLUGINS }

    interface Target {
        List<SafeFs.FileEntry> list(String path) throws IOException;

        byte[] read(String path, long max) throws IOException;

        void write(String path, byte[] data) throws IOException;

        default void upload(String path, InputStream in) throws IOException {
            write(path, MarketplaceService.readLimited(in, MAX_REMOTE_FILE));
        }

        default InputStream open(String path) throws IOException {
            return new java.io.ByteArrayInputStream(read(path, MAX_REMOTE_FILE));
        }

        void delete(String path) throws IOException;

        void mkdir(String path) throws IOException;

        void rename(String from, String to) throws IOException;

        List<PluginInspector.PluginInfo> plugins() throws IOException;

        default boolean supportsArchive() {
            return false;
        }

        default void zip(String path, OutputStream out) throws IOException {
            throw new IOException("Nicht unterstützt");
        }

        default int unzip(String path, InputStream in) throws IOException {
            throw new IOException("Nicht unterstützt");
        }
    }

    interface Resolver {
        /** Checks permissions for {@code mode} on the template or service {@code name} and returns the target, or throws. */
        Target resolve(String name, AccessContext access, Mode mode) throws IOException;
    }

    /** Target backed by a local folder (templates, or services on the head node). */
    static Target local(SafeFs fs) {
        return new Target() {
            @Override
            public List<SafeFs.FileEntry> list(String path) throws IOException {
                return fs.list(path);
            }

            @Override
            public byte[] read(String path, long max) throws IOException {
                return fs.read(path, max);
            }

            @Override
            public void write(String path, byte[] data) throws IOException {
                fs.write(path, data);
            }

            @Override
            public InputStream open(String path) throws IOException {
                return fs.open(path);
            }

            @Override
            public void upload(String path, InputStream in) throws IOException {
                fs.writeStream(path, in, 1024L * 1024 * 1024);
            }

            @Override
            public void delete(String path) throws IOException {
                fs.delete(path);
            }

            @Override
            public void mkdir(String path) throws IOException {
                fs.mkdir(path);
            }

            @Override
            public void rename(String from, String to) throws IOException {
                fs.rename(from, to);
            }

            @Override
            public List<PluginInspector.PluginInfo> plugins() throws IOException {
                return PluginInspector.inspect(fs.root().resolve("plugins"));
            }

            @Override
            public boolean supportsArchive() {
                return true;
            }

            @Override
            public void zip(String path, OutputStream out) throws IOException {
                fs.zip(path, out);
            }

            @Override
            public int unzip(String path, InputStream in) throws IOException {
                return fs.unzip(path, in, 4L * 1024 * 1024 * 1024);
            }
        };
    }

    private static boolean isJar(String path) {
        String lower = path == null ? "" : path.toLowerCase(Locale.ROOT);
        return lower.endsWith(".jar") || lower.endsWith(".jar.disabled");
    }

    private static String cleanName(String name) {
        String file = Path.of(name == null ? "" : name).getFileName().toString();
        if (file.isBlank() || file.equals(".") || file.equals("..")) {
            throw new BadRequestResponse("Ungültiger Dateiname");
        }
        return file;
    }

    /** A relative path from a folder upload: every segment must be a valid name, no "..", no absolute paths. */
    static String cleanRelative(String path) {
        String[] segments = (path == null ? "" : path.replace('\\', '/')).split("/");
        StringBuilder result = new StringBuilder();
        for (String segment : segments) {
            if (segment.isEmpty()) {
                continue;
            }
            if (segment.equals(".") || segment.equals("..") || segment.contains(":")) {
                throw new BadRequestResponse("Ungültiger Pfad: " + path);
            }
            result.append(result.isEmpty() ? "" : "/").append(segment);
        }
        if (result.isEmpty()) {
            throw new BadRequestResponse("Ungültiger Dateiname");
        }
        return result.toString();
    }

    private static String join(String dir, String file) {
        String base = dir == null ? "" : dir.replace('\\', '/');
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base.isEmpty() ? file : base + "/" + file;
    }

    static void register(Javalin app, String base, Resolver resolver, AuditLog audit, String auditPrefix) {
        app.get(base + "/files", ctx -> {
            Target target = resolver.resolve(ctx.pathParam("name"), Api.access(ctx), Mode.READ);
            ctx.json(target.list(ctx.queryParam("path")));
        });

        app.get(base + "/files/content", ctx -> {
            Target target = resolver.resolve(ctx.pathParam("name"), Api.access(ctx), Mode.READ);
            String path = Api.query(ctx, "path");
            byte[] data = target.read(path, SafeFs.MAX_TEXT_SIZE);
            boolean binary = false;
            for (int i = 0; i < Math.min(data.length, 8192); i++) {
                if (data[i] == 0) {
                    binary = true;
                    break;
                }
            }
            ObjectNode result = Json.object();
            result.put("path", path);
            result.put("size", data.length);
            result.put("binary", binary);
            if (!binary) {
                result.put("content", new String(data, StandardCharsets.UTF_8));
            }
            ctx.json(result);
        });

        app.put(base + "/files/content", ctx -> {
            String path = Api.query(ctx, "path");
            AccessContext access = Api.access(ctx);
            Target target = resolver.resolve(ctx.pathParam("name"), access, isJar(path) ? Mode.PLUGINS : Mode.WRITE);
            byte[] data = ctx.bodyAsBytes();
            if (data.length > SafeFs.MAX_TEXT_SIZE) {
                throw new BadRequestResponse("Datei ist zu groß für den Editor");
            }
            target.write(path, data);
            audit.log(access, auditPrefix + ".file.write", ctx.pathParam("name"), path);
            ctx.json(Api.ok());
        });

        app.post(base + "/files/upload", ctx -> {
            AccessContext access = Api.access(ctx);
            List<UploadedFile> files = ctx.uploadedFiles("files");
            if (files.isEmpty()) {
                throw new BadRequestResponse("Keine Dateien im Upload");
            }
            boolean jars = files.stream().anyMatch(f -> isJar(f.filename()));
            Target target = resolver.resolve(ctx.pathParam("name"), access, jars ? Mode.PLUGINS : Mode.WRITE);
            String dir = ctx.queryParam("path");
            // Folder uploads send each file's relative path ("LuckPerms/config.yml") alongside it.
            List<String> relative = ctx.formParams("paths");
            List<String> written = new ArrayList<>();
            for (int i = 0; i < files.size(); i++) {
                UploadedFile file = files.get(i);
                String name = relative.size() == files.size() ? cleanRelative(relative.get(i)) : cleanName(file.filename());
                String path = join(dir, name);
                try (InputStream in = file.content()) {
                    target.upload(path, in);
                }
                written.add(path);
            }
            audit.log(access, auditPrefix + ".file.upload", ctx.pathParam("name"), String.join(", ", written));
            ctx.json(Json.object().put("ok", true).put("count", written.size()));
        });

        app.post(base + "/files/mkdir", ctx -> {
            AccessContext access = Api.access(ctx);
            Target target = resolver.resolve(ctx.pathParam("name"), access, Mode.WRITE);
            String path = Api.required(Api.body(ctx), "path");
            target.mkdir(path);
            audit.log(access, auditPrefix + ".file.mkdir", ctx.pathParam("name"), path);
            ctx.json(Api.ok());
        });

        app.post(base + "/files/rename", ctx -> {
            AccessContext access = Api.access(ctx);
            JsonNode body = Api.body(ctx);
            String from = Api.required(body, "from");
            String to = Api.required(body, "to");
            Target target = resolver.resolve(ctx.pathParam("name"), access, isJar(from) || isJar(to) ? Mode.PLUGINS : Mode.WRITE);
            target.rename(from, to);
            audit.log(access, auditPrefix + ".file.rename", ctx.pathParam("name"), from + " → " + to);
            ctx.json(Api.ok());
        });

        app.delete(base + "/files", ctx -> {
            AccessContext access = Api.access(ctx);
            String path = Api.query(ctx, "path");
            Target target = resolver.resolve(ctx.pathParam("name"), access, isJar(path) ? Mode.PLUGINS : Mode.WRITE);
            target.delete(path);
            audit.log(access, auditPrefix + ".file.delete", ctx.pathParam("name"), path);
            ctx.json(Api.ok());
        });

        app.get(base + "/files/download", ctx -> {
            Target target = resolver.resolve(ctx.pathParam("name"), Api.access(ctx), Mode.READ);
            String path = Api.query(ctx, "path");
            String name = Path.of(path).getFileName().toString().replace("\"", "");
            ctx.header("Content-Disposition", "attachment; filename=\"" + name + "\"");
            ctx.contentType("application/octet-stream");
            ctx.result(target.read(path, MAX_REMOTE_FILE));
        });

        app.get(base + "/archive", ctx -> {
            Target target = resolver.resolve(ctx.pathParam("name"), Api.access(ctx), Mode.READ);
            if (!target.supportsArchive()) {
                throw new BadRequestResponse("Archiv-Download ist hier nicht verfügbar");
            }
            String path = ctx.queryParam("path");
            String name = ctx.pathParam("name").replaceAll("[^A-Za-z0-9_\\-]", "_") + ".zip";
            ctx.header("Content-Disposition", "attachment; filename=\"" + name + "\"");
            ctx.contentType("application/zip");
            target.zip(path == null ? "" : path, ctx.outputStream());
        });

        app.post(base + "/archive", ctx -> {
            AccessContext access = Api.access(ctx);
            // An archive may contain plugins, so importing one needs the plugin permission.
            Target target = resolver.resolve(ctx.pathParam("name"), access, Mode.PLUGINS);
            if (!target.supportsArchive()) {
                throw new BadRequestResponse("Archiv-Import ist hier nicht verfügbar");
            }
            UploadedFile file = ctx.uploadedFile("file");
            if (file == null) {
                throw new BadRequestResponse("Keine Datei im Upload");
            }
            int count;
            try (InputStream in = file.content()) {
                count = target.unzip(ctx.queryParam("path") == null ? "" : ctx.queryParam("path"), in);
            }
            audit.log(access, auditPrefix + ".archive.import", ctx.pathParam("name"), file.filename() + " (" + count + " Dateien)");
            ctx.json(Json.object().put("ok", true).put("count", count));
        });

        app.get(base + "/plugins", ctx -> {
            Target target = resolver.resolve(ctx.pathParam("name"), Api.access(ctx), Mode.READ);
            ctx.json(target.plugins());
        });

        app.post(base + "/plugins/toggle", ctx -> {
            AccessContext access = Api.access(ctx);
            Target target = resolver.resolve(ctx.pathParam("name"), access, Mode.PLUGINS);
            String file = cleanName(Api.required(Api.body(ctx), "file"));
            if (file.equals("nexonet-bridge.jar")) {
                throw new BadRequestResponse("Das NexoNet-Bridge-Plugin wird automatisch verwaltet");
            }
            String to = file.endsWith(".disabled") ? file.substring(0, file.length() - ".disabled".length()) : file + ".disabled";
            target.rename("plugins/" + file, "plugins/" + to);
            audit.log(access, auditPrefix + ".plugin.toggle", ctx.pathParam("name"), file + " → " + to);
            ctx.json(Api.ok());
        });

        app.delete(base + "/plugins", ctx -> {
            AccessContext access = Api.access(ctx);
            Target target = resolver.resolve(ctx.pathParam("name"), access, Mode.PLUGINS);
            String file = cleanName(Api.query(ctx, "file"));
            if (!isJar(file)) {
                throw new BadRequestResponse("Nur Plugin-Jars können hier gelöscht werden");
            }
            target.delete("plugins/" + file);
            audit.log(access, auditPrefix + ".plugin.delete", ctx.pathParam("name"), file);
            ctx.json(Api.ok());
        });

        app.post(base + "/plugins/upload", ctx -> {
            AccessContext access = Api.access(ctx);
            Target target = resolver.resolve(ctx.pathParam("name"), access, Mode.PLUGINS);
            List<String> names = new ArrayList<>();
            for (UploadedFile file : ctx.uploadedFiles("files")) {
                String name = cleanName(file.filename());
                if (!name.toLowerCase(Locale.ROOT).endsWith(".jar")) {
                    throw new BadRequestResponse(name + " ist keine .jar-Datei");
                }
                try (InputStream in = file.content()) {
                    target.upload("plugins/" + name, in);
                }
                names.add(name);
            }
            if (names.isEmpty()) {
                throw new BadRequestResponse("Keine Dateien im Upload");
            }
            audit.log(access, auditPrefix + ".plugin.upload", ctx.pathParam("name"), String.join(", ", names));
            ctx.json(Json.object().put("ok", true).put("count", names.size()));
        });
    }
}
