package dev.becerritoo.minemories.client;

/** 每半秒显影一次。色板稳定后才申请真彩，避免覆盖显影过程或临时分区图。 */
final class PrintPalette {
    private int hash;
    private long sampleAt;
    private boolean sampled;

    int hash() { return hash; }

    boolean changed(byte[] pixels, long now) {
        if (sampled && now < sampleAt) return false;
        sampleAt = now + 100;
        int next = java.util.Arrays.hashCode(pixels);
        if (sampled && hash == next) return false;
        sampled = true;
        hash = next;
        return true;
    }
}
