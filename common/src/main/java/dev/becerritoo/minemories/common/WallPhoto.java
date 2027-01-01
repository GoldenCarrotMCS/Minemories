package dev.becerritoo.minemories.common;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.UUID;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;

/** 协议 6 可选墙贴。实例决定访问权限，客户端不提交作品 ID、文件名或裁切范围。 */
public final class WallPhoto {
    public static final String PREFIX = "minemories:wall/1/";
    public static final int ARCHIVE_BYTES = 4 * 1024 * 1024;
    public static final int GRID = 4;
    public static final int TILE_EDGE = 960;
    public static final int MAX_BYTES = 512 * 1024;
    public static final int RANGE = 32;
    public static final int MAX_BLOCKS = 16;
    public static final int MAX_QUARTERS = MAX_BLOCKS * 4;

    public static boolean validSize(int width, int height) {
        return width >= 1 && width <= MAX_QUARTERS && height >= 1 && height <= MAX_QUARTERS;
    }
    private static final int HEADER = 26;

    private WallPhoto() { }

    public record Tag(UUID wall, UUID photo, int width, int height) {
        public Tag {
            if (!validSize(width, height)) throw new IllegalArgumentException();
        }

        public String marker() { return PREFIX + wall + "/" + photo + "/" + width + "/" + height; }

        public static Tag parse(String value) {
            if (value == null || value.length() > 100 || !value.startsWith(PREFIX)) return null;
            String[] parts = value.substring(PREFIX.length()).split("/", -1);
            if (parts.length != 4) return null;
            try {
                var tag = new Tag(UUID.fromString(parts[0]), UUID.fromString(parts[1]),
                        Integer.parseInt(parts[2]), Integer.parseInt(parts[3]));
                return tag.marker().equals(value) ? tag : null;
            } catch (IllegalArgumentException invalid) { return null; }
        }

        /** 近看按投影取图，同时限制长短边；服务器按实际源图裁切，不放大。 */
        public int limit() {
            int longest = Math.max(width, height);
            return Math.min(1920, 1080 * longest / Math.min(width, height));
        }

        public int legacyLimit() { return Math.min(limit(), Math.max(width, height) * 128); }

        public boolean accepts(int edge) { return edge == tier(edge) || edge == legacyLimit(); }

        public int tier(double projected) {
            int wanted = projected <= 128 ? 128 : projected <= 512 ? 512 : projected <= 1024 ? 1024 : 1920;
            return Math.min(limit(), wanted);
        }
    }

    public record Request(long id, UUID wall, int limit, long knownRevision) {
        public byte[] encode() {
            return ByteBuffer.allocate(36).put((byte) Protocol.VERSION).put((byte) Protocol.WALL_REQUEST)
                    .putLong(id).putLong(wall.getMostSignificantBits()).putLong(wall.getLeastSignificantBits())
                    .putShort((short) limit).putLong(knownRevision).array();
        }

        public static Request decode(byte[] bytes) {
            if (bytes.length != 36 || bytes[0] != Protocol.VERSION || bytes[1] != Protocol.WALL_REQUEST) return null;
            var in = ByteBuffer.wrap(bytes).position(2);
            var request = new Request(in.getLong(), new UUID(in.getLong(), in.getLong()), in.getShort(), in.getLong());
            return request.limit >= 128 && request.limit <= 1920 ? request : null;
        }
    }

    /** 扩展请求只含已授权墙贴上的固定格号，沿用墙照分片和过期规则。 */
    public record Tile(long id, UUID wall, int index, long knownRevision) {
        public Tile {
            if (index < 0 || index >= GRID * GRID) throw new IllegalArgumentException();
        }
        public byte[] encode() {
            return ByteBuffer.allocate(37).put(new Request(id, wall, TILE_EDGE, knownRevision).encode())
                    .put((byte) index).array();
        }
        public static Tile decode(byte[] data) {
            if (data.length != 37 || Byte.toUnsignedInt(data[36]) >= GRID * GRID) return null;
            var request = Request.decode(java.util.Arrays.copyOf(data, 36));
            return request == null || request.limit != TILE_EDGE ? null
                    : new Tile(request.id, request.wall, data[36], request.knownRevision);
        }

        public java.awt.Rectangle region(java.awt.Rectangle crop) {
            int x = index % GRID, y = index / GRID;
            int left = x * crop.width / GRID, top = y * crop.height / GRID;
            return new java.awt.Rectangle(crop.x + left, crop.y + top,
                    (x + 1) * crop.width / GRID - left, (y + 1) * crop.height / GRID - top);
        }
    }

    /** 零 UUID 表示本人手持。色板摘要仅用于识别显影和分区预览，不能授权。 */
    public record PrintRequest(long id, int map, UUID frame, int palette, long knownRevision) {
        public static final UUID HAND = new UUID(0, 0);
        public static final int EDGE = 1024;

        public byte[] encode() {
            return ByteBuffer.allocate(42).put((byte) Protocol.VERSION).put((byte) Protocol.PRINT_REQUEST)
                    .putLong(id).putInt(map).putLong(frame.getMostSignificantBits()).putLong(frame.getLeastSignificantBits())
                    .putInt(palette).putLong(knownRevision).array();
        }

        public static PrintRequest decode(byte[] bytes) {
            if (bytes.length != 42 || bytes[0] != Protocol.VERSION || bytes[1] != Protocol.PRINT_REQUEST) return null;
            var in = ByteBuffer.wrap(bytes).position(2);
            var request = new PrintRequest(in.getLong(), in.getInt(), new UUID(in.getLong(), in.getLong()),
                    in.getInt(), in.getLong());
            return request.map < 0 ? null : request;
        }
    }

    /** 空内容且修订非零表示复用已授权缓存；空内容修订零表示不可用。 */
    public static byte[] part(long id, long revision, byte[] jpeg, int offset) {
        if (jpeg.length > MAX_BYTES || offset < 0 || (offset != 0 && offset >= jpeg.length))
            throw new IllegalArgumentException();
        int count = Math.min(Protocol.CHUNK_BYTES, jpeg.length - offset);
        return ByteBuffer.allocate(HEADER + count).put((byte) Protocol.VERSION).put((byte) Protocol.WALL_PART)
                .putLong(id).putLong(revision).putInt(jpeg.length).putInt(offset).put(jpeg, offset, count).array();
    }

    public static final class Stream {
        private final long id;
        private long revision;
        private byte[] data;
        private int offset;

        public Stream(long id) { this.id = id; }
        public long revision() { return revision; }

        /** 迟到、重复、越界或错序的包不改变接收状态。完成后只返回一次。 */
        public byte[] accept(byte[] bytes) {
            if (bytes.length < HEADER || bytes[0] != Protocol.VERSION || bytes[1] != Protocol.WALL_PART) return null;
            var in = ByteBuffer.wrap(bytes).position(2);
            if (in.getLong() != id) return null;
            long version = in.getLong();
            int total = in.getInt();
            if (total < 0 || total > MAX_BYTES || in.getInt() != offset || total < offset
                    || in.remaining() != Math.min(Protocol.CHUNK_BYTES, total - offset)
                    || (total > 0 && version == 0)) return null;
            if (data == null) {
                data = new byte[total];
                revision = version;
            } else if (offset == data.length || total != data.length || version != revision) return null;
            int count = in.remaining();
            in.get(data, offset, count);
            offset += count;
            return offset == total ? data : null;
        }
    }

    /** 无论来自底库还是网络，先看 JPEG 头并约束解码尺寸，再分配像素。 */
    public static BufferedImage decode(byte[] bytes, int limit) throws IOException {
        if (bytes.length < 3 || bytes.length > MAX_BYTES || limit < 1 || limit > 1920
                || bytes[0] != (byte) 0xff || bytes[1] != (byte) 0xd8) throw new IOException("无效墙照");
        var readers = ImageIO.getImageReadersByFormatName("JPEG");
        if (!readers.hasNext()) throw new IOException("缺少 JPEG 解码器");
        var reader = readers.next();
        try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            reader.setInput(input, true, true);
            int w = reader.getWidth(0), h = reader.getHeight(0);
            if (w < 1 || h < 1 || w > limit || h > limit || Math.min(w, h) > 1080)
                throw new IOException("墙照尺寸越界");
            return reader.read(0);
        } finally { reader.dispose(); }
    }
}
