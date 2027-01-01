package dev.becerritoo.minemories.common;

import java.io.*;
import java.util.*;

/** 一次请求只返回自己的五张封面，合计不超过一条插件消息。 */
public record VideoShelf(List<Entry> entries) {
    public static final int LIMIT = 5, THUMB = 4700;

    public VideoShelf {
        entries = List.copyOf(entries);
        if (entries.size() > LIMIT) throw new IllegalArgumentException();
    }

    public record Entry(UUID id, int count, int fps, long bytes, byte[] jpeg, ClipName name) {
        public Entry(UUID id, int count, int fps, long bytes, byte[] jpeg) {
            this(id, count, fps, bytes, jpeg, ClipName.legacy(id));
        }

        public Entry named(ClipName label) { return new Entry(id, count, fps, bytes, jpeg, label); }

        public Entry {
            if (!Video.validCount(count, fps) || bytes <= 0 || jpeg.length == 0 || jpeg.length > THUMB)
                throw new IllegalArgumentException("录像信息无效");
        }

        public static Entry make(UUID id, int count, int fps, long bytes, byte[] first) throws IOException {
            var thumbnail = PhotoResize.rgb(Video.read(first), 160, 90);
            return new Entry(id, count, fps, bytes, Video.encode(thumbnail, THUMB, true));
        }

        public java.awt.image.BufferedImage thumbnail() throws IOException {
            var image = WallPhoto.decode(jpeg, 160);
            if (image.getWidth() != 160 || image.getHeight() != 90) throw new IOException("缩略图尺寸无效");
            return image;
        }
    }

    public byte[] packet(boolean canPlay) throws IOException {
        return packet(canPlay, false);
    }

    public byte[] packet(boolean canPlay, boolean names) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var out = new DataOutputStream(bytes)) {
            out.writeByte(entries.size());
            for (Entry entry : entries) {
                out.writeLong(entry.id.getMostSignificantBits());
                out.writeLong(entry.id.getLeastSignificantBits());
                out.writeShort(entry.count);
                out.writeByte(entry.fps);
                out.writeLong(entry.bytes);
                out.writeShort(entry.jpeg.length);
                out.write(entry.jpeg);
                if (names) {
                    out.writeUTF(entry.name.title());
                    out.writeUTF(entry.name.author());
                }
            }
        }
        return new Video(names ? Video.NAMED_SHELF : Video.SHELF, Video.NONE, canPlay ? 1 : 0, bytes.toByteArray()).encode();
    }

    public static VideoShelf read(Video packet) throws IOException {
        boolean names = packet.kind() == Video.NAMED_SHELF;
        if (!names && packet.kind() != Video.SHELF) throw new IOException("非录像目录");
        var entries = new ArrayList<Entry>();
        try (var in = new DataInputStream(new ByteArrayInputStream(packet.image()))) {
            int count = in.readUnsignedByte();
            if (count > LIMIT) throw new IOException("录像数量越界");
            for (int i = 0; i < count; i++) {
                var id = new UUID(in.readLong(), in.readLong());
                int frames = in.readUnsignedShort(), rate = in.readUnsignedByte();
                long size = in.readLong();
                int length = in.readUnsignedShort();
                if (length > THUMB || length > in.available()) throw new IOException("封面长度无效");
                var entry = new Entry(id, frames, rate, size, in.readNBytes(length));
                entries.add(names ? entry.named(new ClipName(in.readUTF(), in.readUTF())) : entry);
            }
            if (in.read() != -1) throw new IOException("目录尾部异常");
        } catch (IllegalArgumentException invalid) { throw new IOException(invalid); }
        return new VideoShelf(entries);
    }
}
