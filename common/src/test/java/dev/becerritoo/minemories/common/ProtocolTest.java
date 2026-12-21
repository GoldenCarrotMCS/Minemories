package dev.becerritoo.minemories.common;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProtocolTest {
    @Test void rearNoticesCarryOnlySessionAndKnownHint() throws Exception {
        for (var hint : Protocol.RearHint.values()) {
            var message = new Protocol.RearNotice(0x12345678, hint);
            assertEquals(message, Protocol.decodeRearNotice(message.encode()));
        }
        var bytes = new Protocol.RearNotice(42, Protocol.RearHint.NO_LENS).encode();
        for (int length : new int[]{0, 2, 6, 8})
            assertThrows(Protocol.ProtocolException.class, () -> Protocol.decodeRearNotice(java.util.Arrays.copyOf(bytes, length)));
        for (int index : new int[]{0, 1, 6}) {
            var bad = bytes.clone();
            bad[index] = -1;
            assertThrows(Protocol.ProtocolException.class, () -> Protocol.decodeRearNotice(bad));
        }
    }

    @Test void rearControlsBindSlotAndSessionAndOnlyStepCarriesADial() throws Exception {
        for (var action : Protocol.RearAction.values()) {
            var step = action == Protocol.RearAction.STEP ? new Protocol.DialStep(Protocol.Dial.WB, -1) : null;
            var control = new Protocol.RearControl(78456, 8, action, step);
            assertEquals(control, Protocol.decodeRearControl(control.encode()));
        }
        byte[] step = new Protocol.RearControl(7, 5, Protocol.RearAction.STEP,
                new Protocol.DialStep(Protocol.Dial.ISO, 1)).encode();
        assertThrows(Protocol.ProtocolException.class, () -> Protocol.decodeRearControl(java.util.Arrays.copyOf(step, 8)));
        for (int index : new int[]{6, 7, 9, 11}) {
            byte[] bad = step.clone();
            bad[index] = 99;
            assertThrows(Protocol.ProtocolException.class, () -> Protocol.decodeRearControl(bad));
        }
        step[7] = (byte) Protocol.RearAction.SHOOT.ordinal();
        assertThrows(Protocol.ProtocolException.class, () -> Protocol.decodeRearControl(step));
    }

    @Test void rearReplyIncludesConfirmedCameraAndDialsButNoShutterToken() throws Exception {
        var state = new Protocol.RearState(45678, new Protocol.CameraStatus(PhotoProfile.CLEAR, 0, 62, 64),
                new Protocol.DialState(Protocol.Scene.PORTRAIT, 3));
        assertEquals(state, Protocol.decodeRearState(state.encode()));
        for (int index : new int[]{7, 11}) {
            byte[] bad = state.encode();
            bad[index] = Protocol.CAMERA_TRIGGER;
            assertThrows(Protocol.ProtocolException.class, () -> Protocol.decodeRearState(bad));
        }
    }

    @Test void photoViewerAcceptsOnlyCompleteOrderedPaletteImages() {
        var stream = new Protocol.PhotoStream();
        byte[] image = new byte[MapPaletteCodec.MURAL_PIXEL_COUNT];
        for (int i = 0; i < image.length; i++) image[i] = (byte) (4 + (i % 241));
        for (int i = 0; i < 16; i++) {
            byte[] packet = Protocol.photoStrip(12, image, i);
            assertTrue(packet.length <= Protocol.MAX_PACKET_BYTES);
            var result = stream.accept(packet);
            if (i < 15) org.junit.jupiter.api.Assertions.assertNull(result);
            else org.junit.jupiter.api.Assertions.assertArrayEquals(image, result);
        }
        for (int i = 0; i < 16; i++)
            org.junit.jupiter.api.Assertions.assertNull(stream.accept(Protocol.photoStrip(i == 2 ? 11 : 12, image, i)));
        byte[] old = java.util.Arrays.copyOf(image, MapPaletteCodec.PIXEL_COUNT);
        org.junit.jupiter.api.Assertions.assertArrayEquals(old, stream.accept(Protocol.photoStrip(1, old, 0)));
        assertEquals(1, stream.mapId());
        old[0] = 0;
        org.junit.jupiter.api.Assertions.assertNull(stream.accept(Protocol.photoStrip(1, old, 0)));
    }

    @Test void onlySingleStepsOnDialsAndExplicitEditFlagsAreAccepted() throws Exception {
        for (var dial : Protocol.Dial.values()) {
            for (int step : new int[]{-1, 1}) {
                assertEquals(new Protocol.DialStep(dial, step), Protocol.decodeDial(Protocol.encodeDial(dial, step)));
            }
        }
        for (byte[] bad : new byte[][]{{6, 12, 42, 1}, {6, 12, 20, 2}, {6, 12, 20, 1, 0}, {6, 12}})
            assertThrows(Protocol.ProtocolException.class, () -> Protocol.decodeDial(bad));
        assertTrue(Protocol.decodeEdit(Protocol.encodeEdit(true)));
        assertFalse(Protocol.decodeEdit(Protocol.encodeEdit(false)));
        assertThrows(Protocol.ProtocolException.class, () -> Protocol.decodeEdit(new byte[]{6, 15, 2}));
        assertEquals(new Protocol.DialState(Protocol.Scene.PORTRAIT, 3),
                Protocol.decodeDialState(Protocol.encodeDialState(Protocol.Scene.PORTRAIT, 3)));
        assertThrows(Protocol.ProtocolException.class, () -> Protocol.decodeDialState(new byte[]{6, 13, 0, 1}));
    }

    @Test
    void requestRoundTrip() throws Exception {
        assertEquals(42L, Protocol.decodeRequest(Protocol.encodeRequest(42L)).requestId());
        var camera = Protocol.decodeRequest(Protocol.encodeCameraRequest(43L, "capture", false));
        assertEquals("capture", camera.captureToken());
        assertFalse(camera.publishToDiscord());
    }

    @Test
    void acceptedResponseRoundTrip() throws Exception {
        var input = new Protocol.TicketResponse(7L, true, "ok", "secret", 123L,
                1_048_576, 512_000, 1920, 1080, 0.95f, 30,
                200, true, "Mi servidor");
        var output = Protocol.decodeResponse(Protocol.encodeResponse(input));
        assertTrue(output.accepted());
        assertEquals(input, output);
    }

    @Test
    void deniedResponseRoundTrip() throws Exception {
        var output = Protocol.decodeResponse(Protocol.encodeResponse(Protocol.TicketResponse.denied(8L, "No autorizado")));
        assertFalse(output.accepted());
        assertEquals("No autorizado", output.message());
    }

    @Test
    void rejectsTrailingBytes() {
        byte[] valid = Protocol.encodeRequest(1L);
        byte[] invalid = java.util.Arrays.copyOf(valid, valid.length + 1);
        assertThrows(Protocol.ProtocolException.class, () -> Protocol.decodeRequest(invalid));
    }

    @Test
    void uploadBeginChunkAndResultRoundTrip() throws Exception {
        byte[] instax = new byte[MapPaletteCodec.PIXEL_COUNT];
        java.util.Arrays.fill(instax, (byte) 4);
        var begin = new Protocol.UploadBegin(9L, "token", 30_000, 4, "Un recuerdo", true, instax,
                MapPaletteCodec.MURAL_PIXEL_COUNT);
        var decodedBegin = Protocol.decodeUploadBegin(Protocol.encodeUploadBegin(begin));
        assertEquals(begin.requestId(), decodedBegin.requestId());
        assertEquals(begin.token(), decodedBegin.token());
        assertEquals(begin.totalBytes(), decodedBegin.totalBytes());
        assertEquals(begin.chunkCount(), decodedBegin.chunkCount());
        assertEquals(begin.caption(), decodedBegin.caption());
        assertEquals(begin.includeCoordinates(), decodedBegin.includeCoordinates());
        assertEquals(MapPaletteCodec.MURAL_PIXEL_COUNT, decodedBegin.muralBytes());
        org.junit.jupiter.api.Assertions.assertArrayEquals(instax, decodedBegin.instaxPixels());

        byte[] data = new byte[Protocol.CHUNK_BYTES];
        java.util.Arrays.fill(data, (byte) 42);
        var chunk = Protocol.decodeUploadChunk(Protocol.encodeUploadChunk(9L, 0, data));
        assertEquals(9L, chunk.requestId());
        assertEquals(0, chunk.index());
        org.junit.jupiter.api.Assertions.assertArrayEquals(data, chunk.data());

        var result = new Protocol.UploadResult(9L, true, "Publicado");
        assertEquals(result, Protocol.decodeUploadResult(Protocol.encodeUploadResult(result)));

        var trigger = new Protocol.CameraTrigger("capture", 63, 12);
        assertEquals(trigger, Protocol.decodeCameraTrigger(Protocol.encodeCameraTrigger(trigger)));

        byte[] shutter = Protocol.encodeCameraShutter();
        assertEquals(Protocol.CAMERA_SHUTTER, Protocol.opcode(shutter));
        Protocol.decodeCameraShutter(shutter);
        assertThrows(Protocol.ProtocolException.class,
                () -> Protocol.decodeCameraShutter(new byte[]{Protocol.VERSION, Protocol.CAMERA_SHUTTER, 1}));

        var album = new Protocol.AlbumBegin(11L, 30_000, 2);
        assertEquals(album, Protocol.decodeAlbumBegin(Protocol.encodeAlbumBegin(album)));
        var albumChunk = Protocol.decodeAlbumChunk(Protocol.encodeAlbumChunk(11L, 0, data));
        assertEquals(11L, albumChunk.transferId());
        org.junit.jupiter.api.Assertions.assertArrayEquals(data, albumChunk.data());
    }

    @Test
    void rejectsIntermediateInstaxSizes() {
        assertThrows(IllegalArgumentException.class, () -> new Protocol.UploadBegin(
                9L, "token", 30_000, 2, "", false, new byte[MapPaletteCodec.PIXEL_COUNT * 2], 0));
        assertThrows(IllegalArgumentException.class, () -> new Protocol.UploadBegin(
                9L, "token", 30_000, 2, "", false, new byte[0], 123));
    }
}
