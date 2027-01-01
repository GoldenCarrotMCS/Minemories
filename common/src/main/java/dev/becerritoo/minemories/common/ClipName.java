package dev.becerritoo.minemories.common;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

/** 两个字段在目录中各占最多 74 字节。标题也用作本地文件名的一部分。 */
public record ClipName(String title, String author) {
    public static final int LIMIT = 24;
    public static final String UNKNOWN = "未知作者";

    public ClipName {
        if (!valid(title) || !valid(author)) throw new IllegalArgumentException("无效片名或作者");
    }

    public static boolean valid(String text) {
        if (text == null || text.isBlank() || text.length() > LIMIT || !text.equals(text.strip())
                || text.endsWith(".") || text.equals("..")) return false;
        return text.codePoints().noneMatch(c -> "\\/:*?\"<>|@§".indexOf(c) >= 0 || c == 0xfffd
                || Character.isISOControl(c) || Character.getType(c) == Character.FORMAT
                || Character.getType(c) == Character.SURROGATE || c == 0x2028 || c == 0x2029);
    }

    public static String player(String name) { return valid(name) ? name : UNKNOWN; }

    public static ClipName legacy(UUID id) {
        return new ClipName("旧录像 " + id.toString().substring(0, 8), UNKNOWN);
    }

    public static byte[] packet(int kind, UUID id, String title) {
        if ((kind != Video.UPLOAD_TITLE && kind != Video.RENAME) || !valid(title))
            throw new IllegalArgumentException("无效片名");
        return new Video(kind, id, 0, title.getBytes(StandardCharsets.UTF_8)).encode();
    }

    public static String decode(byte[] data) {
        if (data == null || data.length > 3 * LIMIT) return null;
        var title = new String(data, StandardCharsets.UTF_8);
        return valid(title) ? title : null;
    }
}
