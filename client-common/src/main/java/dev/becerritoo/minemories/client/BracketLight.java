package dev.becerritoo.minemories.client;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import net.minecraft.client.renderer.state.LightmapRenderState;

/** 以首帧 26.3 光照参数计算一对半亮度探针和一个暗部探针，不改写原版贴图。 */
final class BracketLight {
    static final int SIZE = 16;
    private final ByteBuffer[] probes = new ByteBuffer[3];

    BracketLight(LightmapRenderState light) {
        for (int i = 0; i < probes.length; i++)
            probes[i] = ByteBuffer.allocateDirect(SIZE * SIZE * 8).order(ByteOrder.nativeOrder());
        float[] raw = new float[3];
        for (int sky = 0; sky < SIZE; sky++) for (int block = 0; block < SIZE; block++) {
            float level = block / 15f;
            float neutral = .9f * (2 * level - 1) * (2 * level - 1);
            float sun = intensity(sky) * light.skyFactor;
            float lamp = intensity(block) * light.blockFactor;
            float peak = 0;
            for (int c = 0; c < 3; c++) {
                float floor = Math.max(light.ambientColor.get(c), light.nightVisionColor.get(c) * light.nightVisionEffectIntensity);
                float tint = neutral + (1 - neutral) * light.blockLightTint.get(c);
                float boss = 1 - light.bossOverlayWorldDarkening * (c == 0 ? .3f : .4f);
                float total = floor + sun * light.skyLightColor.get(c) + lamp * tint;
                raw[c] = Math.max(0, total * boss - light.darknessEffectScale);
                peak = Math.max(peak, Math.min(1, raw[c]));
            }
            // 原版先截断，再按最高通道提亮。两张半亮探针共享该响应，差值只来自截断前的余量。
            float t = 1 - peak;
            float lift = 1 + light.brightness * t * (1 + t + t * t);
            for (float channel : raw) {
                float display = Math.min(1, channel) * lift;
                float excess = Math.clamp(channel - 1, 0, 1);
                probes[0].putShort(Float.floatToFloat16(.5f * display));
                probes[1].putShort(Float.floatToFloat16(.5f * (display + excess)));
                probes[2].putShort(Float.floatToFloat16(Math.min(1, 2 * display)));
            }
            for (var probe : probes) probe.putShort(Float.floatToFloat16(1));
        }
        for (var probe : probes) probe.flip();
    }

    private static float intensity(int level) { return level / (60f - 3 * level); }

    ByteBuffer frame(int index) { return probes[index - 1].duplicate().order(ByteOrder.nativeOrder()); }
}
