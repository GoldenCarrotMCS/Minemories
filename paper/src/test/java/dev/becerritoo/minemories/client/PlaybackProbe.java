package dev.becerritoo.minemories.client;

import dev.becerritoo.minemories.common.Video;
import java.util.UUID;

/** 仅供 Paper 联动测试跨包访问。解码用同步执行器，虚拟时钟只反映消息和取帧时序。 */
public final class PlaybackProbe {
    private final PlaybackBuffer buffer;

    public PlaybackProbe(UUID wall) { buffer = new PlaybackBuffer(wall, Runnable::run); }

    public boolean receive(byte[] bytes, long now) { return buffer.receive(Video.decode(bytes), now); }
    public int[] poll(long now) { return buffer.poll(now); }
    public void clear() { buffer.clear(); }
}
