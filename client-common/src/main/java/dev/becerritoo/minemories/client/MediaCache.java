package dev.becerritoo.minemories.client;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.regex.Pattern;
import java.util.zip.*;

/** 只存可重新取得的派生数据。所有文件操作均由后台任务执行。 */
final class MediaCache {
    private static final Pattern OWN = Pattern.compile("[0-9a-f]{64}\\.mrc");
    private static final int MAGIC = 0x4d524301, MAX_FILES = 4096;
    private final Path root;
    private final LinkedHashMap<Path, Long> files = new LinkedHashMap<>(64, .75f, true);
    private boolean scanned;
    private long used, hits;
    synchronized long hits() { return hits; }
    private volatile long budget, generation;

    MediaCache(Path root, long bytes) { this.root = root; budget = bytes; }
    record Key(long generation, String hash) {}
    record Stats(int files, long bytes) {}
    interface Reader<T> { T read(DataInputStream in) throws IOException; }
    interface Writer { void write(DataOutputStream out) throws IOException; }

    long generation() { return generation; }
    boolean enabled() { return budget > 0; }

    Key key(long epoch, String scope, String id) {
        if (epoch != generation || !enabled() || scope == null) return null;
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            return new Key(epoch, HexFormat.of().formatHex(digest.digest((scope + "\0" + id)
                    .getBytes(StandardCharsets.UTF_8))));
        } catch (NoSuchAlgorithmException unavailable) { throw new IllegalStateException(unavailable); }
    }

    private boolean available(Key key) {
        return key != null && key.generation == generation && enabled() && OWN.matcher(key.hash + ".mrc").matches();
    }

    private void scan() throws IOException {
        if (Files.isSymbolicLink(root)) throw new IOException("缓存目录不能为链接");
        if (scanned) return;
        files.clear();
        used = 0;
        if (Files.notExists(root, LinkOption.NOFOLLOW_LINKS)) { scanned = true; return; }
        record Item(Path path, long bytes, FileTime time) {}
        var found = new ArrayList<Item>();
        try (var list = Files.newDirectoryStream(root)) {
            for (Path file : list) {
                if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) continue;
                String name = file.getFileName().toString();
                if (!OWN.matcher(name).matches()) {
                    if (name.matches("mira-[0-9]+\\.part") && Files.getLastModifiedTime(file).toMillis()
                            < System.currentTimeMillis() - 86_400_000L) Files.deleteIfExists(file);
                    continue;
                }
                found.add(new Item(file, Files.size(file), Files.getLastModifiedTime(file)));
            }
        }
        found.sort(Comparator.comparing(Item::time));
        for (var item : found) {
            used += item.bytes;
            files.put(item.path, item.bytes);
        }
        trim(0);
        scanned = true;
    }

    private void remove(Path path) throws IOException {
        Files.deleteIfExists(path);
        Long bytes = files.remove(path);
        if (bytes != null) used -= bytes;
    }

    private void trim(long incoming) throws IOException {
        while (!files.isEmpty() && (used + incoming > budget || budget == 0
                || files.size() + (incoming > 0 ? 1 : 0) > MAX_FILES)) remove(files.firstEntry().getKey());
    }

    synchronized Stats manage(long bytes, boolean clear) throws IOException {
        if (clear || bytes != budget) generation++;
        budget = Math.max(0, bytes);
        scanned = false;
        scan();
        if (clear) while (!files.isEmpty()) remove(files.firstEntry().getKey());
        return new Stats(files.size(), used);
    }

    synchronized void discard(Key key) {
        if (available(key) && !Files.isSymbolicLink(root)) {
            try { remove(root.resolve(key.hash + ".mrc")); } catch (IOException ignored) { scanned = false; }
        }
    }

    synchronized <T> T read(Key key, long maxBody, Reader<T> reader) {
        if (!available(key)) return null;
        Path path = root.resolve(key.hash + ".mrc");
        try {
            scan();
            Long size = files.get(path);
            if (size == null) return null;
            if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || size > maxBody + 40 || size != Files.size(path)) throw new IOException();
            T value;
            try (var raw = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS);
                 var stream = new CheckedInputStream(new BufferedInputStream(raw), new CRC32C());
                 var in = new DataInputStream(stream)) {
                if (in.readInt() != MAGIC || !Arrays.equals(in.readNBytes(32), HexFormat.of().parseHex(key.hash)))
                    throw new IOException();
                value = reader.read(in);
                int crc = (int) stream.getChecksum().getValue();
                if (in.readInt() != crc || in.read() != -1) throw new IOException();
            }
            try { Files.setLastModifiedTime(path, FileTime.fromMillis(System.currentTimeMillis())); }
            catch (IOException ignored) { /* 只读时仍可命中 */ }
            hits++;
            return value;
        } catch (IOException | RuntimeException corrupt) {
            discard(key);
            return null;
        }
    }

    synchronized void write(Key key, long bodyBytes, Writer writer) {
        if (!available(key) || bodyBytes <= 0 || bodyBytes > budget - 40) return;
        Path path = root.resolve(key.hash + ".mrc");
        try {
            scan();
            Files.createDirectories(root);
            long total = bodyBytes + 40;
            if (Files.getFileStore(root).getUsableSpace() < total + (128L << 20)) return;
            if (files.containsKey(path)) remove(path);
            trim(total);
            Path temp = Files.createTempFile(root, "mira-", ".part");
            try {
                try (var stream = new CheckedOutputStream(new BufferedOutputStream(Files.newOutputStream(temp)), new CRC32C());
                     var out = new DataOutputStream(stream)) {
                    out.writeInt(MAGIC);
                    out.write(HexFormat.of().parseHex(key.hash));
                    writer.write(out);
                    out.writeInt((int) stream.getChecksum().getValue());
                }
                if (Files.size(temp) != total) throw new IOException("缓存长度异常");
                Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                files.put(path, total);
                used += total;
            } finally { Files.deleteIfExists(temp); }
        } catch (IOException | RuntimeException unavailable) { scanned = false; }
    }

    static byte[] bytes(DataInputStream in, int limit) throws IOException {
        int size = in.readInt();
        if (size < 1 || size > limit) throw new IOException("无效缓存长度");
        byte[] bytes = new byte[size];
        in.readFully(bytes);
        return bytes;
    }
}
