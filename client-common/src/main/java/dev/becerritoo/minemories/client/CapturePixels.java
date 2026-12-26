package dev.becerritoo.minemories.client;

import java.nio.ByteBuffer;

final class CapturePixels {
    private CapturePixels() { }

    // 仅作提示，不用亮度阈值过滤夜景，也不因纯黑而丢弃玩家的作品。
    static boolean allBlack(ByteBuffer rgba) {
        for (int i = 0; i < rgba.limit(); i += 4) {
            if ((rgba.get(i) | rgba.get(i + 1) | rgba.get(i + 2)) != 0) return false;
        }
        return rgba.limit() != 0;
    }
}
