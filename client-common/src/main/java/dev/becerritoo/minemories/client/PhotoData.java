package dev.becerritoo.minemories.client;

import dev.becerritoo.minemories.common.FilmProcess;

/** 截图快照。构造与读取时均复制 PNG；非空拍摄令牌表示这张照片来自实体相机。 */
public record PhotoData(byte[] pngBytes, int width, int height, long capturedAtEpochMillis,
                        String cameraCaptureToken, DepthPlane plane, Exposure.Result exposure, FilmProcess process) {
    public PhotoData(byte[] bytes, int width, int height, long captured, String token, DepthPlane plane, Exposure.Result exposure) {
        this(bytes, width, height, captured, token, plane, exposure, FilmProcess.NORMAL);
    }
    public PhotoData(byte[] bytes, int width, int height, long captured, String token, DepthPlane plane) {
        this(bytes, width, height, captured, token, plane, null);
    }
    Shot shot() { return exposure == null ? Shot.DEFAULT : exposure.shot(); }
    dev.becerritoo.minemories.common.PhotoProfile profile() {
        return shot().focused(dev.becerritoo.minemories.common.PhotoProfile.fromToken(cameraCaptureToken));
    }
    public PhotoData(byte[] bytes, int width, int height, long captured, String token) {
        this(bytes, width, height, captured, token, null);
    }

    public PhotoData {
        pngBytes = pngBytes.clone();
        cameraCaptureToken = cameraCaptureToken == null ? "" : cameraCaptureToken;
    }

    public PhotoData(byte[] pngBytes, int width, int height, long capturedAtEpochMillis) {
        this(pngBytes, width, height, capturedAtEpochMillis, "");
    }

    public PhotoData uploadCopy() {
        return exposure == null && plane == null ? this : new PhotoData(pngBytes, width, height, capturedAtEpochMillis, cameraCaptureToken);
    }

    public boolean cameraCapture() {
        return !cameraCaptureToken.isBlank();
    }

    @Override
    public byte[] pngBytes() {
        return pngBytes.clone();
    }
}
