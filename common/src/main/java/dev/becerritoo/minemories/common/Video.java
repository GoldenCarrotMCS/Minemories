package dev.becerritoo.minemories.common;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.UUID;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageOutputStream;

/** 协议 6 的可选扩展。每帧最多传两个有限大小的 JPEG 分片，不传文件名、路径或 AVI。 */
public record Video(int kind, UUID id, int value, byte[] image) {
    public static final int HELLO = 24, ACCESS = 25, BEGIN = 26, READY = 27, UPLOAD = 28,
            FRAME = 29, STOP = 30, RESULT = 31,
            SUBSCRIBE = 32, BEGIN_24 = 33, BEGIN_60 = 34, CLOCK = 35, BUFFER = 36,
            REPEAT_SUPPORTED = 37, REPEAT = 38,
            PROBE = 39, SHARE = 40, OFFSET = 41, CANCEL = 42,
            CAPABLE = 43, WIDE_24 = 44, WIDE_60 = 45, WATCH = 46, WIDE_FRAME = 47, CACHED = 48, MISS = 49,
            HD_CAPABLE = 50, HD_WATCH = 51, HD_24 = 52, HD_60 = 53,
            HD_FIRST = 54, HD_LAST = 55, HD_FRAME = 56,
            ADAPT = 57, COPY = 58, SHELF = 59, SELECT = 60,
            // 61 为 Protocol.LOCAL_SAVE，不能归入视频消息。
            NAMES = 62, UPLOAD_TITLE = 63, RENAME = 64, NAMED_SHELF = 65;
    public static final int WIDTH = 320, HEIGHT = 180, FPS = 60, MAX = FPS * 30, BYTES = Protocol.CHUNK_BYTES;
    private static final int HEADER = 20;
    public static final UUID NONE = new UUID(0, 0);

    public static boolean opcode(int code) {
        return code >= HELLO && code <= SELECT || code >= NAMES && code <= NAMED_SHELF;
    }

    public Video {
        boolean valid = switch (kind) {
            case ADAPT -> value == 180 || value == 360 || value == 720;
            case COPY -> value < MAX && value > 0 && image != null && image.length == 2 && copies(image) < value;
            case NAMES -> value == 0;
            case UPLOAD_TITLE, RENAME -> value == 0 && ClipName.decode(image) != null;
            case NAMED_SHELF, SHELF, SELECT -> value == 0 || value == 1;
            case SHARE -> value >= 64 && value <= 1024;
            case OFFSET -> value >= 0 && value < MAX;
            case HD_CAPABLE, HD_WATCH, CAPABLE, WATCH, MISS, PROBE, CANCEL, HELLO, SUBSCRIBE, READY, STOP, REPEAT_SUPPORTED -> value == 0;
            case ACCESS, RESULT -> value == 0 || value == 1;
            case HD_24, HD_60, BEGIN, BEGIN_24, BEGIN_60, WIDE_24, WIDE_60 -> validCount(value, rate(kind));
            case CLOCK -> value >= 1 && value <= MAX && image != null && image.length == 10;
            case REPEAT -> value > 0 && value < MAX && image != null && image.length == 2
                    && copies(image) > 0 && copies(image) <= MAX - value;
            case HD_FIRST -> value >= 0 && value < MAX && image != null && image.length == BYTES;
            case HD_LAST, HD_FRAME, CACHED, WIDE_FRAME, UPLOAD, FRAME, BUFFER -> value >= 0 && value < MAX;
            default -> false;
        };
        if (!valid || id == null || image == null || image.length > BYTES
                || (kind == UPLOAD_TITLE || kind == RENAME || kind == NAMED_SHELF || kind == COPY || kind == SHELF || kind == HD_FIRST || kind == HD_LAST || kind == HD_FRAME || kind == UPLOAD || kind == FRAME || kind == WIDE_FRAME || kind == BUFFER || kind == CLOCK || kind == REPEAT) != (image.length > 0))
            throw new IllegalArgumentException("短片消息越界");
    }

    private static int copies(byte[] data) {
        return Short.toUnsignedInt(ByteBuffer.wrap(data).getShort());
    }

    public static byte[] copy(UUID wall, int target, int source) {
        if (source < 0 || source >= target) throw new IllegalArgumentException("无效来源帧");
        return new Video(COPY, wall, target, ByteBuffer.allocate(2).putShort((short) source).array()).encode();
    }

    public int source() {
        if (kind != COPY) throw new IllegalStateException("非引用帧");
        return copies(image);
    }

    public int uploadCount() {
        return switch (kind) {
            case UPLOAD -> 1;
            case REPEAT -> copies(image);
            default -> throw new IllegalStateException("非上传帧");
        };
    }

    public static int rate(int kind) {
        return switch (kind) {
            case BEGIN -> 8;
            case HD_24, BEGIN_24, WIDE_24 -> 24;
            case HD_60, BEGIN_60, WIDE_60 -> 60;
            default -> throw new IllegalArgumentException("无效短片上传");
        };
    }

    public static boolean validCount(int count, int fps) {
        return (fps == 8 || fps == 24 || fps == 60) && count > 0 && count <= fps * 30;
    }

    /** HD 仅允许一个完整包，或一个固定长度的前缀紧接一个尾包。 */
    public static byte[][] hdPackets(UUID id, int index, byte[] frame) {
        if (frame.length <= BYTES) return new byte[][]{new Video(HD_FRAME, id, index, frame).encode()};
        if (frame.length > WideFrame.HD.limit) throw new IllegalArgumentException("高清帧过大");
        return new byte[][]{
                new Video(HD_FIRST, id, index, java.util.Arrays.copyOf(frame, BYTES)).encode(),
                new Video(HD_LAST, id, index, java.util.Arrays.copyOfRange(frame, BYTES, frame.length)).encode()
        };
    }

    public byte[] finishHd(Video first) {
        if (first == null && kind == HD_FRAME) return image;
        if (kind != HD_LAST || first == null || first.kind != HD_FIRST
                || !id.equals(first.id) || value != first.value) throw new IllegalArgumentException("高清分片不匹配");
        return ByteBuffer.allocate(BYTES + image.length).put(first.image).put(image).array();
    }

    public record Movie(int fps, byte[][] frames) {
        public Movie {
            if (!validCount(frames.length, fps)) throw new IllegalArgumentException("无效短片");
        }

        /** 对端未声明支持时，仍然逐帧发送。重复段带起始帧号，接收方可校验顺序。 */
        public Video upload(UUID transfer, int index, boolean repeatSupported) {
            var run = repeat(transfer, index, repeatSupported);
            return run != null ? run : new Video(UPLOAD, transfer, index, frames[index]);
        }

        public Video repeat(UUID transfer, int index, boolean repeatSupported) {
            if (repeatSupported && index > 0 && java.util.Arrays.equals(frames[index - 1], frames[index])) {
                int end = index + 1;
                while (end < frames.length && java.util.Arrays.equals(frames[index], frames[end])) end++;
                return new Video(REPEAT, transfer, index,
                        ByteBuffer.allocate(2).putShort((short) (end - index)).array());
            }
            return null;
        }
    }

    /** 以纳秒锚定播放位置，负值为开播前的预缓冲期。 */
    public record Clock(int fps, int count, long position, boolean paused, boolean loop) {
        public Clock {
            if (!validCount(count, fps) || position < -1_000_000_000L || position > 601_000_000_000L)
                throw new IllegalArgumentException("无效放映时钟");
        }

        public byte[] encode(UUID wall) {
            var body = ByteBuffer.allocate(10).put((byte) fps)
                    .put((byte) ((paused ? 1 : 0) | (loop ? 2 : 0))).putLong(position);
            return new Video(CLOCK, wall, count, body.array()).encode();
        }

        public static Clock decode(Video packet) {
            if (packet.kind != CLOCK) throw new IllegalArgumentException();
            var body = ByteBuffer.wrap(packet.image);
            int fps = body.get(), flags = body.get();
            if ((flags & ~3) != 0) throw new IllegalArgumentException();
            return new Clock(fps, packet.value, body.getLong(), (flags & 1) != 0, (flags & 2) != 0);
        }

        public int frame(long sinceSync) {
            long nanos = paused ? position : position + sinceSync;
            if (nanos < 0) return -1;
            int slot = slot(nanos, fps);
            return loop ? slot % count : slot < count ? slot : -1;
        }
    }

    public static byte[] signal(int kind, UUID id, int value) {
        return new Video(kind, id, value, new byte[0]).encode();
    }

    public byte[] encode() {
        return ByteBuffer.allocate(HEADER + image.length).put((byte) Protocol.VERSION).put((byte) kind)
                .putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits())
                .putShort((short) value).put(image).array();
    }

    public static Video decode(byte[] packet) {
        if (packet.length < HEADER || packet.length > HEADER + BYTES || packet[0] != Protocol.VERSION)
            throw new IllegalArgumentException("无效短片消息");
        var in = ByteBuffer.wrap(packet).position(2);
        UUID id = new UUID(in.getLong(), in.getLong());
        int value = Short.toUnsignedInt(in.getShort());
        byte[] image = new byte[in.remaining()];
        in.get(image);
        return new Video(packet[1], id, value, image);
    }

    public static BufferedImage read(byte[] data) throws IOException {
        if (data.length > BYTES) throw new IOException("短片帧过大");
        var image = WallPhoto.decode(data, WIDTH);
        if (image.getWidth() != WIDTH || image.getHeight() != HEIGHT) throw new IOException("无效短片尺寸");
        return image;
    }

    public static byte[] jpeg(BufferedImage image) throws IOException {
        if (image.getWidth() != WIDTH || image.getHeight() != HEIGHT) throw new IOException("无效短片尺寸");
        return encode(image, BYTES, false);
    }

    static byte[] encode(BufferedImage image, int limit, boolean wide) throws IOException {
        var writer = ImageIO.getImageWritersByFormatName("JPEG").next();
        try {
            var options = writer.getDefaultWriteParam();
            options.setCompressionMode(javax.imageio.ImageWriteParam.MODE_EXPLICIT);
            if (options instanceof javax.imageio.plugins.jpeg.JPEGImageWriteParam jpeg)
                jpeg.setOptimizeHuffmanTables(true);
            for (float quality : wide ? new float[]{.82f, .68f, .52f, .38f, .26f, .17f, .10f} : new float[]{.82f, .58f, .35f}) {
                options.setCompressionQuality(quality);
                var bytes = new ByteArrayOutputStream();
                try (var stream = new MemoryCacheImageOutputStream(bytes)) {
                    writer.setOutput(stream);
                    writer.write(null, new javax.imageio.IIOImage(image, null, null), options);
                }
                if (bytes.size() <= limit) return bytes.toByteArray();
            }
            throw new IOException("短片帧过大");
        } finally { writer.dispose(); }
    }

    // 先乘后除，避免 60 Hz 的非整数帧周期在循环时积累误差。
    public static int slot(long nanos, int fps) {
        return (int) (Math.clamp(nanos, 0L, 602_000_000_000L) * fps / 1_000_000_000L);
    }
}
