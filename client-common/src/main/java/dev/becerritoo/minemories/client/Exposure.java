package dev.becerritoo.minemories.client;

import dev.becerritoo.minemories.common.LinearRgb;
import dev.becerritoo.minemories.common.PhotoProfile;

/** 单个在途帧，固定大小的线性 RGB 累积器。慢门使用实际采样间隔的梯形积分。 */
final class Exposure {
    private static final float[] LINEAR = new float[256];
    static {
        for (int i = 0; i < LINEAR.length; i++) LINEAR[i] = valueOf(i);
    }
    final Shot shot;
    final boolean safe;
    private CaptureOrientation orientation;
    private final ViewfinderMeter.Reference referenceFrame;
    BracketLight light;
    final long created = System.nanoTime();
    private volatile long deadline = created + 20_000_000_000L;

    // 最后一帧已完整读回。大尺寸景深、调色和 PNG 编码另计时，不能占用采集窗口。
    void processing(long now) { deadline = now + 60_000_000_000L; }
    boolean expired(long now) { return now - deadline >= 0; }

    volatile boolean reading;
    int count;
    long first, last;
    private float[] sum;
    private int[] previous;
    private float weight;
    private FrameAlignment.Pose origin;
    private GpuDepthPlane reference;
    private byte[] samples;

    GpuDepthPlane reference() { return reference; }
    Exposure(Shot shot) { this(shot, CaptureOrientation.NORMAL, null); }
    Exposure(Shot shot, CaptureOrientation orientation, ViewfinderMeter.Reference referenceFrame) {
        this(shot, orientation, referenceFrame, false);
    }

    Exposure(Shot shot, CaptureOrientation orientation, ViewfinderMeter.Reference referenceFrame, boolean safe) {
        this.safe = safe;
        this.shot = safe ? PhotoCaptureMode.single(shot) : shot;
        this.orientation = orientation;
        this.referenceFrame = referenceFrame;
    }

    CaptureOrientation orientation(long now, java.util.function.IntBinaryOperator pixel) {
        return orientation(now, shot.width(), shot.height(), pixel);
    }

    CaptureOrientation orientation(long now, int width, int height, java.util.function.IntBinaryOperator pixel) {
        if (count == 0 && orientation == CaptureOrientation.NORMAL && referenceFrame != null
                && referenceFrame.inverted(shot, now, width, height, pixel)) orientation = CaptureOrientation.ROTATE_180;
        return orientation;
    }

    boolean due(long now) {
        if (reading) return false;
        var drive = shot.drive();
        if (count == 0 || drive.millis == 0) return true;
        long interval = drive.millis * 1_000_000L / (drive.count - 1);
        return now - last >= interval || now - first >= drive.millis * 1_000_000L;
    }
    boolean finalFrame(long now) {
        var drive = shot.drive();
        return count + 1 >= drive.count || count > 0 && drive.millis > 0 && now - first >= drive.millis * 1_000_000L;
    }
    void add(int[] pixels, long now, FrameAlignment.Pose pose, GpuDepthPlane depth) {
        var mode = shot.drive();
        if (count > 0 && (sum.length != pixels.length * 3 || now <= last)) throw new IllegalArgumentException("帧序列无效");
        FrameAlignment alignment = null;
        if (mode.align()) {
            if (pose == null || depth == null || pose.width() * pose.height() != pixels.length)
                throw new FrameAlignment.Failure("多帧配准缺少投影或深度，请改用单张拍摄。");
            if (count == 0) {
                origin = pose;
                reference = depth;
                previous = pixels;
                if (mode == Shot.Drive.STACK) samples = new byte[pixels.length];
            } else alignment = new FrameAlignment(origin, reference, pose, depth);
        }
        if (count == 0) { first = now; sum = new float[pixels.length * 3]; }
        int accepted = 0;
        float dt = count == 0 ? 0 : (now - last) / 1_000_000f;
        float gain = mode.gain(count);
        boolean extended = mode == Shot.Drive.BRACKET && count == 2;
        for (int i = 0; i < pixels.length; i++) {
            int source = i;
            if (alignment != null) {
                source = alignment.source(i % pose.width(), i / pose.width());
                if (source < 0 || !FrameAlignment.consistent(previous[i], pixels[source], gain)
                        || (extended && !matchedProbe(i, pixels[source]))) {
                    if (extended) {
                        for (int k = 0; k < 3; k++) sum[3 * i + k] = LINEAR[previous[i] >> (16 - k * 8) & 255];
                    }
                    continue;
                }
                accepted++;
            }
            if (samples != null) samples[i]++;
            int j = i * 3;
            for (int shift = 16; shift >= 0; shift -= 8, j++) {
                int code = pixels[source] >> shift & 255;
                float value = LINEAR[code];
                switch (mode) {
                    case SLOW, PAN -> { if (count > 0) sum[j] += dt * .5f * (value + LINEAR[previous[i] >> shift & 255]); }
                    case TRAIL -> sum[j] = Math.max(sum[j], value);
                    case BRACKET -> {
                        // 复用累积器暂存已配准的对照码值，负号区分缺失样本，避免再分配整张 UHD 帧。
                        if (count == 0) sum[j] = value;
                        else if (count == 1) sum[j] = -1 - code;
                        else {
                            int base = previous[i] >> shift & 255;
                            if (extended) {
                                int control = -1 - (int) sum[j];
                                int delta = code - control;
                                // 同一增益下的差值能抵消不随贴图缩放的雾色、发光等分量。
                                sum[j] = delta > 2 ? valueOf(base + 2 * delta) : LINEAR[base];
                            } else if (base < 80 && Math.abs(code - 2 * base) <= 3 && code > base && sum[j] == LINEAR[base]) {
                                sum[j] = (sum[j] + valueOf(code / gain)) * .5f;
                            }
                        }
                    }
                    default -> sum[j] += value;
                }
            }
        }
        if (alignment != null && accepted * 2 < pixels.length)
            throw new FrameAlignment.Failure("多帧重合区域不足，请稳定机位后重拍。");
        if (mode.integrate()) previous = pixels;
        weight = switch (mode) { case SLOW, PAN -> weight + dt; case TRAIL, BRACKET -> 1; default -> count + 1; };
        last = now;
        count++;
    }
    // 扩展贴图只可能增亮。任一通道明显变暗、超出响应范围或缺少对照时，整像素保留首帧。
    private boolean matchedProbe(int i, int sample) {
        for (int shift = 16, j = 3 * i; shift >= 0; shift -= 8, j++) {
            int control = -1 - (int) sum[j];
            int code = sample >> shift & 255;
            int base = previous[i] >> shift & 255;
            if (control < 0 || code < control - 2 || code > 2 * control + 2 || code > base + 2) return false;
        }
        return true;
    }

    static float valueOf(float code) {
        return code <= 10.31475f ? code / (255 * 12.92f) : (float) Math.pow((code / 255.0 + .055) / 1.055, 2.4);
    }
    record Result(Shot shot, int frames, long millis, short[] linear, int white, byte[] samples) {
        Result(Shot shot, int frames, long millis, short[] linear, int white) {
            this(shot, frames, millis, linear, white, null);
        }

        LinearRgb negative(int width, int height) {
            return linear == null ? null : new LinearRgb(width, height, white, linear);
        }
    }
    Result finish(int[] pixels, int width, int height) {
        if (shot.drive() == Shot.Drive.BRACKET && count != shot.drive().count)
            throw new IllegalStateException("光照包围采样不完整");
        if (count < 2 || weight <= 0) throw new IllegalStateException("有效采样不足");
        int white = shot.drive() == Shot.Drive.BRACKET ? 12288 : 65535;
        short[] linear = new short[sum.length];
        for (int i = 0, j = 0; i < pixels.length; i++) {
            double divisor = samples == null ? weight : samples[i];
            for (int k = 0; k < 3; k++, j++) {
                linear[j] = (short) Math.min(65535, Math.round(sum[j] / divisor * white));
            }
        }
        sum = null;
        previous = null;
        var data = new Result(shot, count, (last - first) / 1_000_000L, linear, white, samples);
        samples = null;
        // 仅生成 A 图与初次回放，暗房后续始终使用未压缩的 linear。
        PhotoProfile.CLEAR.renderLinear(data.negative(width, height), 0, pixels);
        return data;
    }
}
