package dev.becerritoo.minemories.client;

import dev.becerritoo.minemories.common.VideoShelf;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.*;

final class ClipCovers {
    private record Cover(byte[] jpeg, BufferedImage image) {}
    private final LinkedHashMap<UUID, Cover> covers = new LinkedHashMap<>(8, .75f, true);

    BufferedImage get(VideoShelf.Entry entry) throws IOException {
        var previous = covers.get(entry.id());
        if (previous != null && Arrays.equals(previous.jpeg(), entry.jpeg())) return previous.image();
        var image = entry.thumbnail();
        covers.put(entry.id(), new Cover(entry.jpeg().clone(), image));
        if (covers.size() > VideoShelf.LIMIT) covers.pollFirstEntry();
        return image;
    }

    void clear() { covers.clear(); }
}
