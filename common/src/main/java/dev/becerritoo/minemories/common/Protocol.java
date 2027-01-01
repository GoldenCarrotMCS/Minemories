package dev.becerritoo.minemories.common;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** 客户端与 Paper 共用的二进制协议；消息以协议版本和操作码开头。 */
public final class Protocol {
    public static final String CHANNEL = "minemories:control";
    public static final int VERSION = 6;
    public static final int REQUEST_TICKET = 1;
    public static final int TICKET_RESPONSE = 2;
    public static final int UPLOAD_BEGIN = 3;
    public static final int UPLOAD_CHUNK = 4;
    public static final int UPLOAD_RESULT = 5;
    public static final int CAMERA_TRIGGER = 6;
    public static final int ALBUM_BEGIN = 7;
    public static final int ALBUM_CHUNK = 8;
    public static final int CAMERA_SHUTTER = 9;
    public static final int VIEWFINDER = 10;

    /** 非授权消息，只同步取景框倍率，不含会话令牌。 */
    public static byte[] viewfinder(int mm) {
        return new byte[]{VERSION, VIEWFINDER, (byte) mm};
    }

    public static int viewfinderMm(byte[] payload) {
        if (payload.length != 3 || payload[0] != VERSION || payload[1] != VIEWFINDER) return 35;
        int mm = Byte.toUnsignedInt(payload[2]);
        return Optics.supported(mm) ? mm : 35;
    }

    // 独立消息，旧客户端仍能收到原始三字节焦距。固定占位符不是拍摄凭证。
    public static final int CAMERA_STATUS = 11;
    public record CameraStatus(PhotoProfile profile, int frames, int durability, int maximum) {
        public CameraStatus {
            if (frames < 0 || maximum <= 0 || durability < 0 || durability > maximum)
                throw new IllegalArgumentException("无效的相机状态");
        }
    }

    public static byte[] encodeStatus(CameraStatus status) {
        try {
            var bytes = new ByteArrayOutputStream();
            try (var out = new DataOutputStream(bytes)) {
                out.writeByte(VERSION);
                out.writeByte(CAMERA_STATUS);
                writeString(out, status.profile().captureToken("view"));
                out.writeInt(status.frames());
                out.writeInt(status.durability());
                out.writeInt(status.maximum());
            }
            return bytes.toByteArray();
        } catch (IOException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    public static CameraStatus decodeStatus(byte[] payload) throws ProtocolException {
        try (var in = new DataInputStream(new ByteArrayInputStream(payload))) {
            requireHeader(in, CAMERA_STATUS);
            String info = readString(in);
            var profile = PhotoProfile.fromToken(info);
            if (!profile.captureToken("view").equals(info)) throw new IllegalArgumentException();
            var status = new CameraStatus(profile, in.readInt(), in.readInt(), in.readInt());
            requireFullyRead(in);
            return status;
        } catch (IOException | IllegalArgumentException invalid) {
            throw new ProtocolException("无效的取景参数", invalid);
        }
    }

    public static final int CAMERA_DIAL = 12;
    public static final int DIAL_STATE = 13;
    public static final int CAMERA_PANEL = 14;
    public static final int DIAL_EDIT = 15;
    public static final int PHOTO_STRIP = 16;
    public static final int WALL_REQUEST = 17;
    public static final int WALL_PART = 18;
    public static final int REAR_CONTROL = 19;
    public static final int REAR_STATE = 20;
    public static final int REAR_NOTICE = 21;
    public static final int PRINT_REQUEST = 22;
    public static final int BODY_STATE = 23;
    public static final int LOCAL_SAVE = 61;

    /** 本地保存只传一次性拍摄令牌，不发送图像、路径、坐标或说明。 */
    public static byte[] encodeLocalSave(String token) {
        try {
            var bytes = new ByteArrayOutputStream();
            try (var out = new DataOutputStream(bytes)) {
                out.writeByte(VERSION);
                out.writeByte(LOCAL_SAVE);
                writeString(out, token);
            }
            return requirePacketSize(bytes.toByteArray());
        } catch (IOException impossible) { throw new IllegalStateException(impossible); }
    }

    public static String decodeLocalSave(byte[] payload) throws ProtocolException {
        try (var in = new DataInputStream(new ByteArrayInputStream(payload))) {
            requireHeader(in, LOCAL_SAVE);
            String token = readString(in);
            requireFullyRead(in);
            if (token.isBlank()) throw new IllegalArgumentException();
            return token;
        } catch (IOException | IllegalArgumentException invalid) {
            throw new ProtocolException("无效的本地拍摄凭据", invalid);
        }
    }

    /** 单独发送，旧客户端可忽略，保持原协议 6 背屏状态长度。 */
    public record BodyState(int session, CameraBody body, boolean enabled) {
        public byte[] encode() {
            return java.nio.ByteBuffer.allocate(10).put((byte) VERSION).put((byte) BODY_STATE).putInt(session)
                    .put((byte) body.model().ordinal()).put((byte) body.charge()).put((byte) body.used())
                    .put((byte) (enabled ? 1 : 0)).array();
        }
    }

    public static BodyState decodeBody(byte[] data) throws ProtocolException {
        if (opcode(data) != BODY_STATE || data.length != 10 || data[6] < 0
                || data[6] >= CameraBody.Model.values().length || (data[9] != 0 && data[9] != 1))
            throw new ProtocolException("机身状态格式无效", null);
        try {
            return new BodyState(java.nio.ByteBuffer.wrap(data).getInt(2),
                    new CameraBody(CameraBody.Model.values()[data[6]], data[7], data[8]), data[9] == 1);
        } catch (IllegalArgumentException invalid) {
            throw new ProtocolException("机身状态超出范围", invalid);
        }
    }

    /** 可选的背屏反馈。只传枚举，不接受服务端提供的任意界面文字。 */
    public enum RearHint {
        NO_LENS("只有内置 35 mm，请先携带其他镜头"), NO_FILTER("请先在背包中放入滤镜"),
        OFFHAND("副手滤镜优先，请先取下"), FIXED_ISO("旧版相机感光度固定"),
        BUSY("调节过快，请稍后再试"), RESUME("返回取景"), READY("背屏就绪"), SHOOTING("已接受快门"),
        SNEAK("请先松开潜行再拍摄"), UNAVAILABLE("相机不可用，请检查电量、卡位、耐久和权限"),
        EXPIRED("取景已失效，请重新拿起相机");
        public final String text;
        RearHint(String text) { this.text = text; }
    }

    public record RearNotice(int session, RearHint hint) {
        public byte[] encode() {
            return java.nio.ByteBuffer.allocate(7).put((byte) VERSION).put((byte) REAR_NOTICE)
                    .putInt(session).put((byte) hint.ordinal()).array();
        }
    }

    public static RearNotice decodeRearNotice(byte[] data) throws ProtocolException {
        if (opcode(data) != REAR_NOTICE || data.length != 7 || data[6] < 0 || data[6] >= RearHint.values().length)
            throw new ProtocolException("无效背屏提示", null);
        return new RearNotice(java.nio.ByteBuffer.wrap(data).getInt(2), RearHint.values()[data[6]]);
    }

    // 背屏不模拟望远镜使用动作，独立于右键松手快门。序号只用于关联，不授予拍摄权限。
    public enum RearAction { OPEN, CLOSE, STEP, SHOOT, REFRESH, PANEL }
    public record RearControl(int session, int slot, RearAction action, DialStep change) {
        public byte[] encode() {
            var buffer = java.nio.ByteBuffer.allocate(action == RearAction.STEP ? 12 : 8);
            buffer.put((byte) VERSION).put((byte) REAR_CONTROL).putInt(session).put((byte) slot).put((byte) action.ordinal());
            if (action == RearAction.STEP) buffer.put(encodeDial(change.dial(), change.step()));
            return buffer.array();
        }
    }

    public static RearControl decodeRearControl(byte[] data) throws ProtocolException {
        if (opcode(data) != REAR_CONTROL || data.length < 8 || data[6] < 0 || data[6] > 8
                || data[7] < 0 || data[7] >= RearAction.values().length)
            throw new ProtocolException("无效背屏请求", null);
        var action = RearAction.values()[data[7]];
        if (data.length != (action == RearAction.STEP ? 12 : 8)) throw new ProtocolException("背屏请求长度错误", null);
        var change = action == RearAction.STEP ? decodeDial(java.util.Arrays.copyOfRange(data, 8, 12)) : null;
        return new RearControl(java.nio.ByteBuffer.wrap(data).getInt(2), data[6], action, change);
    }

    public record RearState(int session, CameraStatus camera, DialState dials) {
        public byte[] encode() {
            byte[] status = encodeStatus(camera);
            return java.nio.ByteBuffer.allocate(10 + status.length).put((byte) VERSION).put((byte) REAR_STATE)
                    .putInt(session).put(encodeDialState(dials.scene(), dials.delay())).put(status).array();
        }
    }

    public static RearState decodeRearState(byte[] data) throws ProtocolException {
        if (opcode(data) != REAR_STATE || data.length < 12) throw new ProtocolException("无效背屏状态", null);
        return new RearState(java.nio.ByteBuffer.wrap(data).getInt(2),
                decodeStatus(java.util.Arrays.copyOfRange(data, 10, data.length)),
                decodeDialState(java.util.Arrays.copyOfRange(data, 6, 10)));
    }

    /** 一片为连续的 16 KiB 行数据。原地图一片，512 母图十六片，不是制图台的方形拼块。 */
    public static byte[] photoStrip(int map, byte[] pixels, int index) {
        int stride = MapPaletteCodec.PIXEL_COUNT;
        if ((pixels.length != stride && pixels.length != MapPaletteCodec.MURAL_PIXEL_COUNT)
                || index < 0 || index >= pixels.length / stride) throw new IllegalArgumentException("无效照片分片");
        return java.nio.ByteBuffer.allocate(8 + stride).put((byte) VERSION).put((byte) PHOTO_STRIP)
                .putInt(map).put((byte) (pixels.length / stride)).put((byte) index)
                .put(pixels, index * stride, stride).array();
    }

    /** 连接内只有一张在途照片，乱序或切图即丢弃未完成的图。 */
    public static final class PhotoStream {
        private int map, next;
        private byte[] image;

        /** 仅与 accept 返回的完整图像一起读取。 */
        public int mapId() { return map; }

        public void clear() { image = null; next = 0; }

        public byte[] accept(byte[] packet) {
            int stride = MapPaletteCodec.PIXEL_COUNT;
            if (packet.length != 8 + stride || packet[0] != VERSION || packet[1] != PHOTO_STRIP
                    || (packet[6] != 1 && packet[6] != 16)) {
                clear();
                return null;
            }
            int id = java.nio.ByteBuffer.wrap(packet).getInt(2);
            int index = packet[7];
            if (index == 0) {
                clear();
                map = id;
                image = new byte[packet[6] * stride];
            }
            if (image == null || id != map || next != index || image.length != packet[6] * stride) {
                clear();
                return null;
            }
            System.arraycopy(packet, 8, image, next * stride, stride);
            if (++next < packet[6]) return null;
            byte[] result = image;
            clear();
            return MapPaletteCodec.valid(result) || MapPaletteCodec.validMural(result) ? result : null;
        }
    }


    public static byte[] encodeEdit(boolean editing) {
        return new byte[]{VERSION, DIAL_EDIT, (byte) (editing ? 1 : 0)};
    }

    public static boolean decodeEdit(byte[] data) throws ProtocolException {
        if (opcode(data) != DIAL_EDIT || data.length != 3 || (data[2] != 0 && data[2] != 1))
            throw new ProtocolException("无效的拨盘开关", null);
        return data[2] == 1;
    }

    // 只允许单步拨盘操作，不传客户端自行构造的 PhotoProfile 或菜单动作。
    public enum Dial {
        EV(20, "曝光补偿"), SCENE(19, "场景"), LENS(10, "焦段"), MODE(12, "拍摄模式"),
        APERTURE(13, "光圈"), SHUTTER(14, "快门"), ISO(15, "感光度"),
        FOCUS(28, "对焦"), RANGE(29, "手动距离"), METER(33, "测光"), WB(34, "白平衡"),
        FILTER(11, "滤镜"), WARMTH(21, "冷暖"), GRAIN(22, "颗粒"), VIGNETTE(23, "暗角"), TIMER(16, "定时");
        public final int id;
        public final String label;
        Dial(int id, String label) { this.id = id; this.label = label; }
    }
    public enum Scene {
        CUSTOM("自定义"), AUTO("自动"), LANDSCAPE("风景"), PORTRAIT("人像"), ACTION("运动"), NIGHT("夜景");
        public final String label;
        Scene(String label) { this.label = label; }
    }
    public record DialStep(Dial dial, int step) { }
    public record DialState(Scene scene, int delay) { }

    public static byte[] encodeDial(Dial dial, int step) {
        if (step != 1 && step != -1) throw new IllegalArgumentException("无效步进");
        return new byte[]{VERSION, CAMERA_DIAL, (byte) dial.id, (byte) step};
    }

    public static DialStep decodeDial(byte[] data) throws ProtocolException {
        if (opcode(data) == CAMERA_DIAL && data.length == 4 && (data[3] == 1 || data[3] == -1)) {
            for (Dial dial : Dial.values()) if (dial.id == data[2]) return new DialStep(dial, data[3]);
        }
        throw new ProtocolException("无效的拨盘请求", null);
    }

    public static byte[] encodeDialState(Scene scene, int delay) {
        return new byte[]{VERSION, DIAL_STATE, (byte) scene.ordinal(), (byte) delay};
    }

    public static DialState decodeDialState(byte[] data) throws ProtocolException {
        if (opcode(data) != DIAL_STATE || data.length != 4 || data[2] < 0 || data[2] >= Scene.values().length
                || (data[3] != 0 && data[3] != 3 && data[3] != 10))
            throw new ProtocolException("无效的场景状态", null);
        return new DialState(Scene.values()[data[2]], data[3]);
    }

    public static final int MAX_PACKET_BYTES = 32_768;
    /** 单个分片的数据上限，不含协议头。 */
    public static final int CHUNK_BYTES = 24 * 1024;
    private static final int MAX_STRING_BYTES = 16_384;

    private Protocol() {
    }

    public static byte[] encodeRequest(long requestId) {
        try {
            var bytes = new ByteArrayOutputStream();
            try (var out = new DataOutputStream(bytes)) {
                out.writeByte(VERSION);
                out.writeByte(REQUEST_TICKET);
                out.writeLong(requestId);
            }
            return bytes.toByteArray();
        } catch (IOException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    public static byte[] encodeCameraRequest(long requestId, String captureToken, boolean publishToDiscord) {
        try {
            var bytes = new ByteArrayOutputStream();
            try (var out = new DataOutputStream(bytes)) {
                out.writeByte(VERSION);
                out.writeByte(REQUEST_TICKET);
                out.writeLong(requestId);
                writeString(out, captureToken);
                out.writeBoolean(publishToDiscord);
            }
            return requirePacketSize(bytes.toByteArray());
        } catch (IOException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    /** 短请求默认发布到 Discord；实体相机请求还携带拍摄令牌和发布选项。 */
    public static TicketRequest decodeRequest(byte[] payload) throws ProtocolException {
        try (var in = new DataInputStream(new ByteArrayInputStream(payload))) {
            requireHeader(in, REQUEST_TICKET);
            long requestId = in.readLong();
            if (in.available() == 0) {
                return new TicketRequest(requestId, "", true);
            }
            String captureToken = readString(in);
            boolean publishToDiscord = in.readBoolean();
            requireFullyRead(in);
            return new TicketRequest(requestId, captureToken, publishToDiscord);
        } catch (IOException | IllegalArgumentException exception) {
            throw new ProtocolException("Solicitud inválida", exception);
        }
    }

    public static byte[] encodeResponse(TicketResponse response) {
        try {
            var bytes = new ByteArrayOutputStream();
            try (var out = new DataOutputStream(bytes)) {
                out.writeByte(VERSION);
                out.writeByte(TICKET_RESPONSE);
                out.writeLong(response.requestId());
                out.writeBoolean(response.accepted());
                writeString(out, response.message());
                if (response.accepted()) {
                    writeString(out, response.token());
                    out.writeLong(response.expiresAtEpochMillis());
                    out.writeInt(response.maxBytes());
                    out.writeInt(response.targetBytes());
                    out.writeInt(response.maxWidth());
                    out.writeInt(response.maxHeight());
                    out.writeFloat(response.jpegQuality());
                    out.writeInt(response.cooldownSeconds());
                    out.writeInt(response.maxCaptionCharacters());
                    out.writeBoolean(response.coordinatesAllowed());
                    writeString(out, response.serverName());
                }
            }
            return bytes.toByteArray();
        } catch (IOException exception) {
            throw new IllegalStateException("No se pudo codificar la respuesta", exception);
        }
    }

    public static TicketResponse decodeResponse(byte[] payload) throws ProtocolException {
        try (var in = new DataInputStream(new ByteArrayInputStream(payload))) {
            requireHeader(in, TICKET_RESPONSE);
            long requestId = in.readLong();
            boolean accepted = in.readBoolean();
            String message = readString(in);
            TicketResponse response;
            if (accepted) {
                response = new TicketResponse(
                        requestId,
                        true,
                        message,
                        readString(in),
                        in.readLong(),
                        in.readInt(),
                        in.readInt(),
                        in.readInt(),
                        in.readInt(),
                        in.readFloat(),
                        in.readInt(),
                        in.readInt(),
                        in.readBoolean(),
                        readString(in)
                );
            } else {
                response = TicketResponse.denied(requestId, message);
            }
            requireFullyRead(in);
            return response;
        } catch (IOException | IllegalArgumentException exception) {
            throw new ProtocolException("Respuesta inválida", exception);
        }
    }

    public static byte[] encodeUploadBegin(UploadBegin begin) {
        try {
            var bytes = new ByteArrayOutputStream();
            try (var out = new DataOutputStream(bytes)) {
                out.writeByte(VERSION);
                out.writeByte(UPLOAD_BEGIN);
                out.writeLong(begin.requestId());
                writeString(out, begin.token());
                out.writeInt(begin.totalBytes());
                out.writeInt(begin.chunkCount());
                writeString(out, begin.caption());
                out.writeBoolean(begin.includeCoordinates());
                out.writeInt(begin.instaxPixels().length);
                out.write(begin.instaxPixels());
                out.writeInt(begin.muralBytes());
            }
            return requirePacketSize(bytes.toByteArray());
        } catch (IOException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    public static UploadBegin decodeUploadBegin(byte[] payload) throws ProtocolException {
        try (var in = new DataInputStream(new ByteArrayInputStream(payload))) {
            requireHeader(in, UPLOAD_BEGIN);
            long requestId = in.readLong();
            String token = readString(in);
            int totalBytes = in.readInt();
            int chunkCount = in.readInt();
            String caption = readString(in);
            boolean includeCoordinates = in.readBoolean();
            int instaxLength = in.readInt();
            if (instaxLength != 0 && instaxLength != MapPaletteCodec.PIXEL_COUNT) {
                throw new IllegalArgumentException("Tamaño de Instax inválido");
            }
            byte[] instaxPixels = in.readNBytes(instaxLength);
            if (instaxPixels.length != instaxLength) {
                throw new IllegalArgumentException("Instax incompleta");
            }
            int muralBytes = in.readInt();
            if (muralBytes != 0 && muralBytes != MapPaletteCodec.MURAL_PIXEL_COUNT) {
                throw new IllegalArgumentException("Tamaño de ampliación inválido");
            }
            UploadBegin begin = new UploadBegin(requestId, token, totalBytes, chunkCount, caption,
                    includeCoordinates, instaxPixels, muralBytes);
            requireFullyRead(in);
            return begin;
        } catch (IOException | IllegalArgumentException exception) {
            throw new ProtocolException("Inicio de subida inválido", exception);
        }
    }

    public static byte[] encodeUploadChunk(long requestId, int index, byte[] data) {
        if (data == null || data.length < 1 || data.length > CHUNK_BYTES) {
            throw new IllegalArgumentException("Tamaño de fragmento inválido");
        }
        try {
            var bytes = new ByteArrayOutputStream(data.length + 18);
            try (var out = new DataOutputStream(bytes)) {
                out.writeByte(VERSION);
                out.writeByte(UPLOAD_CHUNK);
                out.writeLong(requestId);
                out.writeInt(index);
                out.writeInt(data.length);
                out.write(data);
            }
            return requirePacketSize(bytes.toByteArray());
        } catch (IOException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    public static UploadChunk decodeUploadChunk(byte[] payload) throws ProtocolException {
        try (var in = new DataInputStream(new ByteArrayInputStream(payload))) {
            requireHeader(in, UPLOAD_CHUNK);
            long requestId = in.readLong();
            int index = in.readInt();
            int length = in.readInt();
            if (index < 0 || length < 1 || length > CHUNK_BYTES || length > in.available()) {
                throw new IllegalArgumentException("Fragmento fuera de límites");
            }
            byte[] data = in.readNBytes(length);
            requireFullyRead(in);
            return new UploadChunk(requestId, index, data);
        } catch (IOException | IllegalArgumentException exception) {
            throw new ProtocolException("Fragmento inválido", exception);
        }
    }

    public static byte[] encodeUploadResult(UploadResult result) {
        try {
            var bytes = new ByteArrayOutputStream();
            try (var out = new DataOutputStream(bytes)) {
                out.writeByte(VERSION);
                out.writeByte(UPLOAD_RESULT);
                out.writeLong(result.requestId());
                out.writeBoolean(result.success());
                writeString(out, result.message());
            }
            return requirePacketSize(bytes.toByteArray());
        } catch (IOException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    public static UploadResult decodeUploadResult(byte[] payload) throws ProtocolException {
        try (var in = new DataInputStream(new ByteArrayInputStream(payload))) {
            requireHeader(in, UPLOAD_RESULT);
            UploadResult result = new UploadResult(in.readLong(), in.readBoolean(), readString(in));
            requireFullyRead(in);
            return result;
        } catch (IOException | IllegalArgumentException exception) {
            throw new ProtocolException("Resultado de subida inválido", exception);
        }
    }

    public static byte[] encodeCameraTrigger(CameraTrigger trigger) {
        try {
            var bytes = new ByteArrayOutputStream();
            try (var out = new DataOutputStream(bytes)) {
                out.writeByte(VERSION);
                out.writeByte(CAMERA_TRIGGER);
                writeString(out, trigger.captureToken());
                out.writeInt(trigger.remainingDurability());
                out.writeInt(trigger.remainingExposures());
            }
            return requirePacketSize(bytes.toByteArray());
        } catch (IOException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    public static CameraTrigger decodeCameraTrigger(byte[] payload) throws ProtocolException {
        try (var in = new DataInputStream(new ByteArrayInputStream(payload))) {
            requireHeader(in, CAMERA_TRIGGER);
            CameraTrigger trigger = new CameraTrigger(readString(in), in.readInt(), in.readInt());
            requireFullyRead(in);
            return trigger;
        } catch (IOException | IllegalArgumentException exception) {
            throw new ProtocolException("Activación de cámara inválida", exception);
        }
    }

    /** 快门消息只有两个头字节；瞄准状态由 Paper 维护。 */
    public static byte[] encodeCameraShutter() {
        return new byte[]{VERSION, CAMERA_SHUTTER};
    }

    public static void decodeCameraShutter(byte[] payload) throws ProtocolException {
        try (var in = new DataInputStream(new ByteArrayInputStream(payload))) {
            requireHeader(in, CAMERA_SHUTTER);
            requireFullyRead(in);
        } catch (IOException | IllegalArgumentException exception) {
            throw new ProtocolException("Disparo de cámara inválido", exception);
        }
    }

    public static byte[] encodeAlbumBegin(AlbumBegin begin) {
        try {
            var bytes = new ByteArrayOutputStream();
            try (var out = new DataOutputStream(bytes)) {
                out.writeByte(VERSION);
                out.writeByte(ALBUM_BEGIN);
                out.writeLong(begin.transferId());
                out.writeInt(begin.totalBytes());
                out.writeInt(begin.chunkCount());
            }
            return requirePacketSize(bytes.toByteArray());
        } catch (IOException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    public static AlbumBegin decodeAlbumBegin(byte[] payload) throws ProtocolException {
        try (var in = new DataInputStream(new ByteArrayInputStream(payload))) {
            requireHeader(in, ALBUM_BEGIN);
            AlbumBegin begin = new AlbumBegin(in.readLong(), in.readInt(), in.readInt());
            if (begin.totalBytes() < 1 || begin.totalBytes() > 2 * 1024 * 1024
                    || begin.chunkCount() < 1
                    || begin.chunkCount() != (begin.totalBytes() + CHUNK_BYTES - 1) / CHUNK_BYTES) {
                throw new IllegalArgumentException("Tamaño de álbum inválido");
            }
            requireFullyRead(in);
            return begin;
        } catch (IOException | IllegalArgumentException exception) {
            throw new ProtocolException("Inicio de álbum inválido", exception);
        }
    }

    public static byte[] encodeAlbumChunk(long transferId, int index, byte[] data) {
        if (data == null || data.length < 1 || data.length > CHUNK_BYTES) {
            throw new IllegalArgumentException("Tamaño de fragmento inválido");
        }
        try {
            var bytes = new ByteArrayOutputStream(data.length + 18);
            try (var out = new DataOutputStream(bytes)) {
                out.writeByte(VERSION);
                out.writeByte(ALBUM_CHUNK);
                out.writeLong(transferId);
                out.writeInt(index);
                out.writeInt(data.length);
                out.write(data);
            }
            return requirePacketSize(bytes.toByteArray());
        } catch (IOException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    public static AlbumChunk decodeAlbumChunk(byte[] payload) throws ProtocolException {
        try (var in = new DataInputStream(new ByteArrayInputStream(payload))) {
            requireHeader(in, ALBUM_CHUNK);
            long transferId = in.readLong();
            int index = in.readInt();
            int length = in.readInt();
            if (index < 0 || length < 1 || length > CHUNK_BYTES || length > in.available()) {
                throw new IllegalArgumentException("Fragmento de álbum fuera de límites");
            }
            AlbumChunk chunk = new AlbumChunk(transferId, index, in.readNBytes(length));
            requireFullyRead(in);
            return chunk;
        } catch (IOException | IllegalArgumentException exception) {
            throw new ProtocolException("Fragmento de álbum inválido", exception);
        }
    }

    public static int opcode(byte[] payload) throws ProtocolException {
        if (payload == null || payload.length < 2 || payload.length > MAX_PACKET_BYTES
                || Byte.toUnsignedInt(payload[0]) != VERSION) {
            throw new ProtocolException("Paquete incompatible", null);
        }
        return Byte.toUnsignedInt(payload[1]);
    }

    private static void requireHeader(DataInputStream in, int expectedOpcode) throws IOException {
        int version = in.readUnsignedByte();
        int opcode = in.readUnsignedByte();
        if (version != VERSION || opcode != expectedOpcode) {
            throw new IllegalArgumentException("Versión u operación incompatible");
        }
    }

    private static void requireFullyRead(DataInputStream in) throws IOException {
        if (in.available() != 0) {
            throw new IllegalArgumentException("Datos adicionales no permitidos");
        }
    }

    private static byte[] requirePacketSize(byte[] payload) {
        if (payload.length > MAX_PACKET_BYTES) {
            throw new IllegalArgumentException("Paquete Minemories demasiado grande");
        }
        return payload;
    }

    private static void writeString(DataOutputStream out, String value) throws IOException {
        byte[] bytes = (value == null ? "" : value).getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_STRING_BYTES) {
            throw new IllegalArgumentException("Cadena demasiado larga");
        }
        out.writeInt(bytes.length);
        out.write(bytes);
    }

    private static String readString(DataInputStream in) throws IOException {
        int length = in.readInt();
        if (length < 0 || length > MAX_STRING_BYTES || length > in.available()) {
            throw new IllegalArgumentException("Longitud de cadena inválida");
        }
        return new String(in.readNBytes(length), StandardCharsets.UTF_8);
    }

    public record TicketRequest(long requestId, String captureToken, boolean publishToDiscord) {
        public TicketRequest(long requestId) {
            this(requestId, "", true);
        }

        public boolean cameraCapture() {
            return captureToken != null && !captureToken.isBlank();
        }
    }

    /** 票据响应。只有授权成功时才会在线上传输令牌、过期时间和图片约束。 */
    public record TicketResponse(
            long requestId,
            boolean accepted,
            String message,
            String token,
            long expiresAtEpochMillis,
            int maxBytes,
            int targetBytes,
            int maxWidth,
            int maxHeight,
            float jpegQuality,
            int cooldownSeconds,
            int maxCaptionCharacters,
            boolean coordinatesAllowed,
            String serverName
    ) {
        public static TicketResponse denied(long requestId, String message) {
            return new TicketResponse(requestId, false, message, "", 0L,
                    0, 0, 0, 0, 0.0f, 0, 0, false, "");
        }
    }

    /** 传输声明。totalBytes 只计 JPEG；相纸随本消息发送，壁画像素紧跟 JPEG 分片传输。 */
    public record UploadBegin(long requestId, String token, int totalBytes, int chunkCount,
                              String caption, boolean includeCoordinates, byte[] instaxPixels,
                              int muralBytes) {
        public UploadBegin {
            instaxPixels = instaxPixels == null ? new byte[0] : instaxPixels.clone();
            if (instaxPixels.length != 0 && instaxPixels.length != MapPaletteCodec.PIXEL_COUNT) {
                throw new IllegalArgumentException("Tamaño de Instax inválido");
            }
            if (muralBytes != 0 && muralBytes != MapPaletteCodec.MURAL_PIXEL_COUNT) {
                throw new IllegalArgumentException("Tamaño de ampliación inválido");
            }
        }

        @Override
        public byte[] instaxPixels() {
            return instaxPixels.clone();
        }
    }

    public record UploadChunk(long requestId, int index, byte[] data) {
        public UploadChunk {
            data = data.clone();
        }

        @Override
        public byte[] data() {
            return data.clone();
        }
    }

    public record UploadResult(long requestId, boolean success, String message) {
    }

    public record CameraTrigger(String captureToken, int remainingDurability, int remainingExposures) {
    }

    public record AlbumBegin(long transferId, int totalBytes, int chunkCount) {
    }

    public record AlbumChunk(long transferId, int index, byte[] data) {
        public AlbumChunk {
            data = data.clone();
        }

        @Override
        public byte[] data() {
            return data.clone();
        }
    }

    public static final class ProtocolException extends Exception {
        public ProtocolException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
