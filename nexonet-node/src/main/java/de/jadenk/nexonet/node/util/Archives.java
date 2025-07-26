package de.jadenk.nexonet.node.util;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.EnumSet;
import java.util.Set;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Extraction of .tar.gz and .zip archives (used for Java runtimes), without extra dependencies. */
public final class Archives {

    private Archives() {
    }

    public static void extract(Path archive, Path target, boolean stripTopLevel) throws IOException {
        String name = archive.getFileName().toString().toLowerCase();
        if (name.endsWith(".zip")) {
            extractZip(archive, target, stripTopLevel);
        } else if (name.endsWith(".tar.gz") || name.endsWith(".tgz")) {
            extractTarGz(archive, target, stripTopLevel);
        } else {
            throw new IOException("Unbekanntes Archivformat: " + name);
        }
    }

    private static Path safeTarget(Path base, String entryName, boolean strip) throws IOException {
        String clean = entryName.replace('\\', '/');
        while (clean.startsWith("./")) {
            clean = clean.substring(2);
        }
        if (strip) {
            int slash = clean.indexOf('/');
            if (slash < 0) {
                return null;
            }
            clean = clean.substring(slash + 1);
        }
        if (clean.isEmpty()) {
            return null;
        }
        Path out = base.resolve(clean).normalize();
        if (!out.startsWith(base)) {
            throw new IOException("Ungültiger Archiveintrag: " + entryName);
        }
        return out;
    }

    public static void extractZip(Path archive, Path target, boolean strip) throws IOException {
        Path base = target.toAbsolutePath().normalize();
        try (ZipInputStream zip = new ZipInputStream(Files.newInputStream(archive))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                Path out = safeTarget(base, entry.getName(), strip);
                if (out == null) {
                    continue;
                }
                if (entry.isDirectory()) {
                    Files.createDirectories(out);
                } else {
                    Files.createDirectories(out.getParent());
                    Files.copy(zip, out, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }

    public static void extractTarGz(Path archive, Path target, boolean strip) throws IOException {
        Path base = target.toAbsolutePath().normalize();
        Files.createDirectories(base);
        try (InputStream in = new BufferedInputStream(new GZIPInputStream(Files.newInputStream(archive), 65536))) {
            byte[] header = new byte[512];
            String longName = null;
            String longLink = null;
            while (true) {
                if (!readFully(in, header)) {
                    break;
                }
                if (isZero(header)) {
                    break;
                }
                String name = longName != null ? longName : string(header, 0, 100);
                String prefix = string(header, 345, 155);
                if (longName == null && !prefix.isEmpty()) {
                    name = prefix + "/" + name;
                }
                long size = octal(header, 124, 12);
                int mode = (int) octal(header, 100, 8);
                char type = (char) header[156];
                String link = longLink != null ? longLink : string(header, 157, 100);
                longName = null;
                longLink = null;

                switch (type) {
                    case 'L' -> {
                        longName = new String(readBytes(in, size), StandardCharsets.UTF_8).trim().replace("\0", "");
                        skipPadding(in, size);
                        continue;
                    }
                    case 'K' -> {
                        longLink = new String(readBytes(in, size), StandardCharsets.UTF_8).trim().replace("\0", "");
                        skipPadding(in, size);
                        continue;
                    }
                    case 'x' -> {
                        String pax = new String(readBytes(in, size), StandardCharsets.UTF_8);
                        skipPadding(in, size);
                        for (String line : pax.split("\n")) {
                            int space = line.indexOf(' ');
                            int eq = line.indexOf('=');
                            if (space < 0 || eq < 0) {
                                continue;
                            }
                            String key = line.substring(space + 1, eq);
                            String value = line.substring(eq + 1);
                            if (key.equals("path")) {
                                longName = value;
                            } else if (key.equals("linkpath")) {
                                longLink = value;
                            }
                        }
                        continue;
                    }
                    case 'g' -> {
                        skip(in, size);
                        skipPadding(in, size);
                        continue;
                    }
                    default -> {
                        // handled below
                    }
                }

                Path out = safeTarget(base, name, strip);
                if (type == '5') {
                    if (out != null) {
                        Files.createDirectories(out);
                    }
                } else if (type == '2') {
                    if (out != null) {
                        Files.createDirectories(out.getParent());
                        Path linkTarget = out.getParent().resolve(link).normalize();
                        if (linkTarget.startsWith(base)) {
                            Files.deleteIfExists(out);
                            Files.createSymbolicLink(out, out.getParent().relativize(linkTarget));
                        }
                    }
                } else if (type == '0' || type == '\0' || type == '7') {
                    if (out == null) {
                        skip(in, size);
                    } else {
                        Files.createDirectories(out.getParent());
                        try (OutputStream os = Files.newOutputStream(out)) {
                            copy(in, os, size);
                        }
                        applyMode(out, mode);
                    }
                    skipPadding(in, size);
                    continue;
                } else {
                    skip(in, size);
                }
                skipPadding(in, size);
            }
        }
    }

    private static void applyMode(Path file, int mode) {
        try {
            Set<PosixFilePermission> perms = EnumSet.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE);
            if ((mode & 0100) != 0) perms.add(PosixFilePermission.OWNER_EXECUTE);
            if ((mode & 0040) != 0) perms.add(PosixFilePermission.GROUP_READ);
            if ((mode & 0010) != 0) perms.add(PosixFilePermission.GROUP_EXECUTE);
            if ((mode & 0004) != 0) perms.add(PosixFilePermission.OTHERS_READ);
            if ((mode & 0001) != 0) perms.add(PosixFilePermission.OTHERS_EXECUTE);
            Files.setPosixFilePermissions(file, perms);
        } catch (UnsupportedOperationException | IOException ignored) {
            // not a POSIX file system
        }
    }

    private static boolean readFully(InputStream in, byte[] buffer) throws IOException {
        int offset = 0;
        while (offset < buffer.length) {
            int read = in.read(buffer, offset, buffer.length - offset);
            if (read < 0) {
                return false;
            }
            offset += read;
        }
        return true;
    }

    private static byte[] readBytes(InputStream in, long size) throws IOException {
        if (size > 1_048_576) {
            throw new IOException("Tar-Header zu groß");
        }
        byte[] data = new byte[(int) size];
        if (!readFully(in, data) && size > 0) {
            throw new IOException("Unerwartetes Ende des Archivs");
        }
        return data;
    }

    private static void copy(InputStream in, OutputStream out, long size) throws IOException {
        byte[] buffer = new byte[65536];
        long remaining = size;
        while (remaining > 0) {
            int read = in.read(buffer, 0, (int) Math.min(buffer.length, remaining));
            if (read < 0) {
                throw new IOException("Unerwartetes Ende des Archivs");
            }
            out.write(buffer, 0, read);
            remaining -= read;
        }
    }

    private static void skip(InputStream in, long size) throws IOException {
        long remaining = size;
        while (remaining > 0) {
            long skipped = in.skip(remaining);
            if (skipped <= 0) {
                if (in.read() < 0) {
                    throw new IOException("Unerwartetes Ende des Archivs");
                }
                skipped = 1;
            }
            remaining -= skipped;
        }
    }

    private static void skipPadding(InputStream in, long size) throws IOException {
        long padding = (512 - (size % 512)) % 512;
        skip(in, padding);
    }

    private static boolean isZero(byte[] block) {
        for (byte b : block) {
            if (b != 0) {
                return false;
            }
        }
        return true;
    }

    private static String string(byte[] data, int offset, int length) {
        int end = offset;
        while (end < offset + length && data[end] != 0) {
            end++;
        }
        return new String(data, offset, end - offset, StandardCharsets.UTF_8);
    }

    private static long octal(byte[] data, int offset, int length) {
        // GNU base-256 encoding for large files
        if ((data[offset] & 0x80) != 0) {
            long value = 0;
            for (int i = offset + 1; i < offset + length; i++) {
                value = (value << 8) | (data[i] & 0xff);
            }
            return value;
        }
        String text = string(data, offset, length).trim();
        return text.isEmpty() ? 0 : Long.parseLong(text, 8);
    }
}
