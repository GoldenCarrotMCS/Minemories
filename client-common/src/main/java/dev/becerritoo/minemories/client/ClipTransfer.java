package dev.becerritoo.minemories.client;

import dev.becerritoo.minemories.common.Video;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.UUID;

/** 指纹仅在客户端比较。用户重新选片且副本完全一致时，才复用中断的随机传输编号。 */
final class ClipTransfer {
    final Video.Movie movie;
    final UUID id;
    final byte[] digest;
    static final int PACKETS_PER_TICK = 3;
    private static final int HEADER = Video.signal(Video.READY, Video.NONE, 0).length;
    private final Payload[] plain, compact;

    record Payload(int bytes, int packets) {
        Payload sent(int length) { return new Payload(bytes - length, packets - 1); }

        int seconds(int kibPerSecond) {
            return Math.max(Math.ceilDiv(bytes, kibPerSecond * 1024),
                    Math.ceilDiv(packets, PACKETS_PER_TICK * 20));
        }
    }

    record Interrupted(UUID id, byte[] digest, long expires, String server) {
        boolean sameServer(String address) {
            return server != null && !server.isBlank() && server.equals(address);
        }
    }

    ClipTransfer(Video.Movie movie, Interrupted resume, long now) {
        this.movie = movie;
        MessageDigest hash;
        try { hash = MessageDigest.getInstance("SHA-256"); }
        catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
        hash.update((byte) movie.fps());
        byte[][] frames = movie.frames();
        plain = new Payload[frames.length + 1];
        compact = new Payload[frames.length + 1];
        plain[frames.length] = compact[frames.length] = new Payload(0, 0);
        // 与指纹一起在后台计算。重复段内任一续传位置都只需发一次 REPEAT。
        boolean nextRepeats = false;
        for (int i = frames.length - 1; i >= 0; i--) {
            hash.update(ByteBuffer.allocate(4).putInt(frames[i].length).array());
            hash.update(frames[i]);
            int parts = frames[i].length > Video.BYTES ? 2 : 1;
            int bytes = frames[i].length + HEADER * parts;
            plain[i] = new Payload(plain[i + 1].bytes + bytes, plain[i + 1].packets + parts);
            boolean repeat = i > 0 && Arrays.equals(frames[i - 1], frames[i]);
            Payload next = compact[i + 1];
            if (!repeat) compact[i] = new Payload(next.bytes + bytes, next.packets + parts);
            else if (nextRepeats) compact[i] = next;
            else compact[i] = new Payload(next.bytes + HEADER + Short.BYTES, next.packets + 1);
            nextRepeats = repeat;
        }
        digest = hash.digest();
        id = resume != null && now < resume.expires && Arrays.equals(digest, resume.digest)
                ? resume.id : UUID.randomUUID();
    }

    // 服务端 90 秒无数据即过期。只有 READY 或成功发送数据才重置暂停额度。
    static int pauseSeconds(long lastProgress, long now) {
        return (int) Math.ceilDiv(Math.clamp(60_000_000_000L - (now - lastProgress), 0L, 60_000_000_000L), 1_000_000_000L);
    }

    Payload remaining(int index, boolean repeatSupported) { return (repeatSupported ? compact : plain)[index]; }
}
