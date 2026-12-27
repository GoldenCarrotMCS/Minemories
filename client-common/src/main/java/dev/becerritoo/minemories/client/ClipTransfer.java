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
    private final int[] suffix;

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
        suffix = new int[frames.length + 1];
        for (int i = frames.length - 1; i >= 0; i--) {
            hash.update(ByteBuffer.allocate(4).putInt(frames[i].length).array());
            hash.update(frames[i]);
            suffix[i] = suffix[i + 1] + frames[i].length + (frames[i].length > Video.BYTES ? 40 : 20);
        }
        digest = hash.digest();
        id = resume != null && now < resume.expires && Arrays.equals(digest, resume.digest)
                ? resume.id : UUID.randomUUID();
    }

    // 服务端 90 秒无数据即过期。只有 READY 或成功发送数据才重置暂停额度。
    static int pauseSeconds(long lastProgress, long now) {
        return (int) Math.ceilDiv(Math.clamp(60_000_000_000L - (now - lastProgress), 0L, 60_000_000_000L), 1_000_000_000L);
    }

    int remaining(int index) { return suffix[index]; }
}
