package dev.becerritoo.minemories.common;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.UUID;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageOutputStream;

/** 协议 6 的可选扩展。一次只传一张有限尺寸的 JPEG，不传文件名、路径或 AVI。 */
public record Video(int kind, UUID id, int value, byte[] image) {
    public static final int HELLO = 24, ACCESS = 25, BEGIN = 26, READY = 27, UPLOAD = 28,
            FRAME = 29, STOP = 30, RESULT = 31;
    public static final int WIDTH = 320, HEIGHT = 180, FPS = 8, MAX = FPS * 30, BYTES = Protocol.CHUNK_BYTES;
    private static final int HEADER = 20;
    public static final UUID NONE = new UUID(0, 0);

    public Video {
        boolean valid = switch (kind) {
            case HELLO, READY, STOP -> value == 0;
            case ACCESS, RESULT -> value == 0 || value == 1;
            case BEGIN -> value >= 1 && value <= MAX;
            case UPLOAD, FRAME -> value >= 0 && value < MAX;
            default -> false;
        };
        if (!valid || id == null || image == null || image.length > BYTES
                || (kind == UPLOAD || kind == FRAME) != (image.length > 0))
            throw new IllegalArgumentException("短片消息越界");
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
        var writer = ImageIO.getImageWritersByFormatName("JPEG").next();
        try {
            var options = writer.getDefaultWriteParam();
            options.setCompressionMode(javax.imageio.ImageWriteParam.MODE_EXPLICIT);
            for (float quality : new float[]{.82f, .58f, .35f}) {
                options.setCompressionQuality(quality);
                var bytes = new ByteArrayOutputStream();
                try (var stream = new MemoryCacheImageOutputStream(bytes)) {
                    writer.setOutput(stream);
                    writer.write(null, new javax.imageio.IIOImage(image, null, null), options);
                }
                if (bytes.size() <= BYTES) return bytes.toByteArray();
            }
            throw new IOException("短片帧过大");
        } finally { writer.dispose(); }
    }

    public static int index(long elapsedNanos, int frames, boolean loop) {
        long frame = Math.max(0L, elapsedNanos) / (1_000_000_000L / FPS);
        return loop ? (int) (frame % frames) : frame >= frames ? -1 : (int) frame;
    }
}
