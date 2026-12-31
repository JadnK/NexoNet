package de.jadenk.nexonet.node.web;

import io.javalin.http.Context;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Large file downloads (backups, exports) that survive a broken connection: the length is sent up front and
 * Range requests are answered, so the browser can resume a download where it stopped instead of starting over.
 * X-Accel-Buffering: no keeps nginx (Nginx Proxy Manager) from spooling the file to its 1 GB temp file first.
 */
final class Downloads {

    private static final Pattern RANGE = Pattern.compile("^bytes=(\\d*)-(\\d*)$");
    private static final DateTimeFormatter HTTP_DATE = DateTimeFormatter.RFC_1123_DATE_TIME.withZone(ZoneOffset.UTC);

    private Downloads() {
    }

    /** False for a resumed download, so the audit log gets one line per download, not one per resume. */
    static boolean isFirstRequest(Context ctx) {
        Range range = parse(ctx.header("Range"), Long.MAX_VALUE);
        return range == null || range.start() == 0;
    }

    static void send(Context ctx, Path file, String downloadName, String contentType) throws IOException {
        long size = Files.size(file);
        long modified = Files.getLastModifiedTime(file).toMillis();
        String etag = "\"" + Long.toHexString(size) + "-" + Long.toHexString(modified) + "\"";
        String lastModified = HTTP_DATE.format(Instant.ofEpochMilli(modified));

        ctx.header("Accept-Ranges", "bytes");
        ctx.header("ETag", etag);
        ctx.header("Last-Modified", lastModified);
        ctx.header("Cache-Control", "private, no-cache");
        ctx.header("X-Accel-Buffering", "no");
        ctx.header("Content-Disposition", "attachment; filename=\"" + downloadName.replace("\"", "") + "\"");
        ctx.contentType(contentType);

        long start = 0;
        long end = size - 1;
        String rangeHeader = ctx.header("Range");
        String ifRange = ctx.header("If-Range");
        boolean rangeApplies = rangeHeader != null
                && (ifRange == null || ifRange.equals(etag) || ifRange.equals(lastModified));
        if (rangeApplies) {
            Range range = parse(rangeHeader, size);
            if (range == null) {
                ctx.status(416);
                ctx.header("Content-Range", "bytes */" + size);
                ctx.res().setContentLengthLong(0);
                return;
            }
            start = range.start();
            end = range.end();
            ctx.status(206);
            ctx.header("Content-Range", "bytes " + start + "-" + end + "/" + size);
        } else {
            ctx.status(200);
        }
        long length = size == 0 ? 0 : end - start + 1;
        ctx.res().setContentLengthLong(length);
        if (length == 0) {
            return;
        }

        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ)) {
            OutputStream out = ctx.res().getOutputStream();
            ByteBuffer buffer = ByteBuffer.allocate(256 * 1024);
            long position = start;
            long remaining = length;
            while (remaining > 0) {
                buffer.clear();
                if (remaining < buffer.capacity()) {
                    buffer.limit((int) remaining);
                }
                int read = channel.read(buffer, position);
                if (read < 0) {
                    break;
                }
                out.write(buffer.array(), 0, read);
                position += read;
                remaining -= read;
            }
            out.flush();
        }
    }

    /** One byte range of a file with the given size; null if absent, malformed or not satisfiable. */
    static Range parse(String header, long size) {
        if (header == null || size <= 0) {
            return null;
        }
        Matcher m = RANGE.matcher(header.trim());
        if (!m.matches() || m.group(1).isEmpty() && m.group(2).isEmpty()) {
            return null; // several ranges (bytes=0-1,5-9) are not needed for downloads
        }
        try {
            if (m.group(1).isEmpty()) {
                long suffix = Long.parseLong(m.group(2)); // bytes=-500: the last 500 bytes
                if (suffix == 0) {
                    return null;
                }
                return new Range(Math.max(0, size - suffix), size - 1);
            }
            long start = Long.parseLong(m.group(1));
            long end = m.group(2).isEmpty() ? size - 1 : Math.min(Long.parseLong(m.group(2)), size - 1);
            if (start >= size || end < start) {
                return null;
            }
            return new Range(start, end);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    record Range(long start, long end) {
    }
}
