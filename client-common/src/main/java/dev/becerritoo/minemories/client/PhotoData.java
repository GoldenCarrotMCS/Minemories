package dev.becerritoo.minemories.client;

/** 截图快照。构造与读取时均复制 PNG；非空拍摄令牌表示这张照片来自实体相机。 */
public record PhotoData(byte[] pngBytes, int width, int height, long capturedAtEpochMillis,
                        String cameraCaptureToken, DepthPlane plane) {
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

    public boolean cameraCapture() {
        return !cameraCaptureToken.isBlank();
    }

    @Override
    public byte[] pngBytes() {
        return pngBytes.clone();
    }
}
