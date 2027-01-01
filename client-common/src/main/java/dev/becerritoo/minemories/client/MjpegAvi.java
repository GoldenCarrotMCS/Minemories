package dev.becerritoo.minemories.client;

import dev.becerritoo.minemories.common.ClipName;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.function.LongSupplier;

/** 单视频流 AVI 1.0。逐帧写入，只有索引常驻内存。写完头和索引后才公开成片。 */
final class MjpegAvi implements AutoCloseable {
    static final int WIDTH = 1920, HEIGHT = 1080, FPS = 60, LIMIT = 30 * FPS;
    static final long RESERVE = 128L << 20;
    private static final int HEADER = 224;
    private static final DateTimeFormatter TITLE = DateTimeFormatter.ofPattern("'短片 'MM月dd日 HH.mm.ss");
    private static final DateTimeFormatter NAME = DateTimeFormatter.ofPattern("'MIRA_'yyyy-MM-dd_HH.mm.ss");
    private final ByteBuffer index = little(16 * LIMIT);
    private final ByteBuffer chunk = little(8);
    private final Path temporary;
    private final FileChannel file;
    private final LongSupplier free;
    private int count, largest;
    private final String author;

    MjpegAvi(Path folder, LongSupplier free) throws IOException {
        this(folder, free, null);
    }

    MjpegAvi(Path folder, LongSupplier free, String author) throws IOException {
        this.author = author;
        this.free = free;
        Files.createDirectories(folder);
        temporary = Files.createTempFile(folder, "mira-", ".part");
        try {
            file = FileChannel.open(temporary, StandardOpenOption.WRITE);
        } catch (IOException e) {
            Files.deleteIfExists(temporary);
            throw e;
        }
    }

    private static ByteBuffer little(int size) {
        return ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN);
    }

    private static ByteBuffer tag(ByteBuffer buffer, String id) {
        return buffer.put(id.getBytes(StandardCharsets.US_ASCII));
    }

    private void write(ByteBuffer bytes) throws IOException {
        while (bytes.hasRemaining()) file.write(bytes);
    }

    int count() { return count; }

    boolean append(byte[] jpeg) throws IOException {
        if (count >= LIMIT) throw new IllegalStateException("超出短片长度");
        if (count == 0) file.position(HEADER);
        long start = file.position();
        long needed = 8L + jpeg.length + (jpeg.length & 1) + 8 + index.capacity();
        if (start + needed >= Integer.MAX_VALUE || free.getAsLong() < RESERVE + needed) return false;
        write(tag(chunk.clear(), "00dc").putInt(jpeg.length).flip());
        write(ByteBuffer.wrap(jpeg));
        if ((jpeg.length & 1) != 0) write(chunk.clear().put((byte) 0).flip());
        // idx1 从 movi 标识本身开始计数，首帧偏移为 4。
        tag(index, "00dc").putInt(0x10).putInt((int) start - HEADER + 4).putInt(jpeg.length);
        largest = Math.max(largest, jpeg.length);
        count++;
        return true;
    }

    Path finish() throws IOException {
        if (count == 0) throw new IOException("没有可保存的视频帧");
        int end = Math.toIntExact(file.position());
        write(tag(chunk.clear(), "idx1").putInt(index.position()).flip());
        write(index.flip());
        var h = little(HEADER);
        tag(h, "RIFF").putInt(Math.toIntExact(file.position()) - 8);
        tag(h, "AVI ");
        tag(h, "LIST").putInt(192);
        tag(h, "hdrl");
        tag(h, "avih").putInt(56).putInt(Math.round(1_000_000f / FPS)).putInt(largest * FPS)
                .putInt(0).putInt(0x10).putInt(count).putInt(0).putInt(1).putInt(largest)
                .putInt(WIDTH).putInt(HEIGHT).position(88);
        tag(h, "LIST").putInt(116);
        tag(h, "strl");
        tag(h, "strh").putInt(56);
        tag(h, "vids");
        tag(h, "MJPG").putInt(0).putInt(0).putInt(0).putInt(1).putInt(FPS).putInt(0)
                .putInt(count).putInt(largest).putInt(-1).putInt(0)
                .putInt(0).putShort((short) WIDTH).putShort((short) HEIGHT);
        tag(h, "strf").putInt(40).putInt(40).putInt(WIDTH).putInt(HEIGHT).putShort((short) 1).putShort((short) 24);
        tag(h, "MJPG").putInt(WIDTH * HEIGHT * 3).putInt(0).putInt(0).putInt(0).putInt(0);
        tag(h, "LIST").putInt(end - HEADER + 4);
        tag(h, "movi");
        file.position(0);
        write(h.flip());
        file.force(true);
        file.close();
        String base = (author == null ? NAME : TITLE).format(LocalDateTime.now());
        for (int suffix = 1; ; suffix++) {
            String number = suffix == 1 ? "" : "_" + suffix;
            String file = author == null ? base + number + ".avi"
                    : LocalClip.filename(new ClipName(base + number, ClipName.player(author)));
            Path target = temporary.resolveSibling(file);
            try { return Files.move(temporary, target); }
            catch (java.nio.file.FileAlreadyExistsException exists) { }
        }
    }

    @Override public void close() throws IOException {
        try { file.close(); }
        finally { Files.deleteIfExists(temporary); }
    }
}
