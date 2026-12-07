package ir.devwebs.staffgen.feature.invhistory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** Disk operations for historical snapshots and optional last-logout files. */
final class SnapshotFiles {
    private final Path directory;
    private final Path historyRoot;

    /** Keep historical records independent of the legacy last-logout format. */
    SnapshotFiles(Path root) {
        directory = root.resolve("snapshots");
        historyRoot = root.resolve("inventory-history");
    }

    /** Append a snapshot without replacing another event at the same timestamp. */
    void archive(UUID owner, Instant now, String kind, byte[] bytes, int cap) throws IOException {
        if (Files.isSymbolicLink(historyRoot)) throw new IOException("Invalid history directory");
        Path folder = historyRoot.resolve(owner.toString());
        String name = now.toEpochMilli() + "-" + kind + "-" + UUID.randomUUID() + ".yml";
        write(folder.resolve(name), bytes);
        trim(folder, cap);
    }

    /** Load descriptors for one player, newest first. */
    List<Snapshot> list(UUID owner) throws IOException {
        return list(historyRoot.resolve(owner.toString()));
    }

    /** Replace a snapshot atomically after its bytes have been written completely. */
    static void write(Path target, byte[] bytes) throws IOException {
        Path parent = target.getParent();
        if (Files.isSymbolicLink(parent))
            throw new IOException("Snapshot directory is a symbolic link");
        Files.createDirectories(parent);
        Path temporary = Files.createTempFile(parent, "snapshot-", ".tmp");
        try {
            Files.write(temporary, bytes);
            Files.move(
                    temporary,
                    target,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    /** Parse only StaffGen-owned snapshot names, preserving newest-first order. */
    private static List<Snapshot> list(Path folder) throws IOException {
        if (Files.isSymbolicLink(folder.getParent())
                || !Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS)) return List.of();
        try (var files = Files.list(folder)) {
            return files.filter(file -> Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS))
                    .map(Snapshot::parse)
                    .filter(Objects::nonNull)
                    .sorted(
                            Comparator.comparing(Snapshot::time)
                                    .reversed()
                                    .thenComparing(Snapshot::file))
                    .toList();
        }
    }

    /** Enforce the per-player retention limit after a successful write. */
    private static void trim(Path folder, int cap) throws IOException {
        var snapshots = list(folder);
        for (int i = cap; i < snapshots.size(); i++) Files.deleteIfExists(snapshots.get(i).file());
    }

    /** Return bounded UTF-8 data and avoid reading files reached through a symbolic link. */
    static String readLimited(Path path, int maxBytes) throws IOException {
        if (Files.isSymbolicLink(path.getParent())
                || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) return "";
        try (var input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            byte[] data = input.readNBytes(maxBytes + 1);
            return data.length > maxBytes ? "" : new String(data, StandardCharsets.UTF_8);
        }
    }

    /** Resolve the data file for the supplied case or player UUID. */
    Path file(UUID id) {
        return directory.resolve(id + ".yml");
    }

    /** Check the saved snapshot against the configured retention window. */
    boolean fresh(Path file, int days) throws IOException {
        return Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                && Files.getLastModifiedTime(file).toMillis()
                        >= System.currentTimeMillis() - TimeUnit.DAYS.toMillis(days);
    }

    /** Delete expired files owned by the feature within its retention window. */
    void prune(int days, int latestDays) throws IOException {
        if (Files.isDirectory(historyRoot, LinkOption.NOFOLLOW_LINKS)) {
            Instant cutoff = Instant.now().minusSeconds(days * 86400L);
            try (var owners = Files.newDirectoryStream(historyRoot)) {
                for (Path owner : owners) {
                    try {
                        UUID.fromString(owner.getFileName().toString());
                    } catch (IllegalArgumentException foreign) {
                        continue;
                    }
                    for (Snapshot snapshot : list(owner))
                        if (snapshot.time().isBefore(cutoff)) Files.deleteIfExists(snapshot.file());
                }
            }
        }
        if (!Files.isDirectory(directory)) return;
        try (DirectoryStream<Path> files = Files.newDirectoryStream(directory, "*.yml")) {
            for (Path file : files) {
                String filename = file.getFileName().toString();
                try {
                    UUID.fromString(filename.substring(0, filename.length() - 4));
                } catch (IllegalArgumentException otherFile) {
                    continue;
                }
                if (!fresh(file, latestDays)) Files.deleteIfExists(file);
            }
        }
    }

    record Snapshot(Path file, Instant time, String kind) {
        /** Parse a file generated by the snapshot writer. */
        static Snapshot parse(Path path) {
            String name = path.getFileName().toString();
            if (!name.matches("[0-9]{13}-(join|quit|auto)-[a-f0-9-]{36}\\.yml")) return null;
            return new Snapshot(
                    path,
                    Instant.ofEpochMilli(Long.parseLong(name.substring(0, 13))),
                    name.substring(14, name.indexOf('-', 14)));
        }
    }
}
