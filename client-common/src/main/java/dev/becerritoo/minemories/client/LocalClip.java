package dev.becerritoo.minemories.client;

import dev.becerritoo.minemories.common.ClipName;
import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.FileTime;
import java.util.regex.Pattern;

/** 本地文件无需额外索引。旧版日期文件仍然可选，改名时不推测原录制者。 */
final class LocalClip {
    private static final Pattern OLD = Pattern.compile("MIRA_(\\d{4}-\\d\\d-\\d\\d)_(\\d\\d\\.\\d\\d\\.\\d\\d)(?:_(\\d+))?\\.avi");

    static ClipName read(Path path) {
        String file = path.getFileName().toString();
        var legacy = OLD.matcher(file);
        if (legacy.matches()) {
            String title = legacy.group(1) + " " + legacy.group(2);
            if (legacy.group(3) != null && legacy.group(3).length() <= 4) title += "-" + legacy.group(3);
            return new ClipName(title, ClipName.UNKNOWN);
        }
        int by = file.indexOf('@');
        if (!file.startsWith("MIRA_") || !file.endsWith(".avi") || by < 6 || by >= file.length() - 4) return null;
        String title = file.substring(5, by), author = file.substring(by + 1, file.length() - 4);
        return ClipName.valid(title) && ClipName.valid(author) ? new ClipName(title, author) : null;
    }

    static String filename(ClipName label) {
        return "MIRA_" + label.title() + "@" + label.author() + ".avi";
    }

    static FileTime modified(Path path) {
        try { return Files.getLastModifiedTime(path, LinkOption.NOFOLLOW_LINKS); }
        catch (IOException ignored) { return FileTime.fromMillis(0); }
    }

    static Path rename(Path folder, Path source, String title) throws IOException {
        var label = read(source);
        if (label == null || !folder.equals(source.getParent()) || !Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS)
                || !Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)) throw new IOException("录像已移动或不可用");
        var target = folder.resolve(filename(new ClipName(title, label.author())));
        if (source.getFileName().toString().equals(target.getFileName().toString())) return source;
        return Files.move(source, target);
    }
}
