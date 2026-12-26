package dev.becerritoo.minemories.common;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CameraBodyTest {
    @Test
    void checksWholeBurstAndKeepsUsageWhenUpgrading() {
        var fresh = CameraBody.STANDARD;
        assertEquals(100, fresh.percent());
        assertEquals(24, fresh.free());
        assertEquals(fresh, fresh.service(CameraBody.Service.CARD));
        assertEquals(fresh, fresh.service(CameraBody.Service.CHARGE));
        var body = new CameraBody(CameraBody.Model.MIRA_01, 2, 22);
        assertNull(body.problem(2));
        assertNotNull(body.problem(3));
        assertNotNull(body.service(CameraBody.Service.CARD).problem(3));
        assertNotNull(body.service(CameraBody.Service.CHARGE).problem(3));
        var upgraded = body.service(CameraBody.Service.UPGRADE);
        assertEquals(new CameraBody(CameraBody.Model.MIRA_02, 50, 22), upgraded);
        assertEquals(42, upgraded.free());
        assertNull(upgraded.problem(3));
        assertEquals(upgraded, upgraded.service(CameraBody.Service.UPGRADE));
        assertEquals(96, upgraded.service(CameraBody.Service.CHARGE).charge());
    }

    @Test
    void validatesOptionalPacketWithoutChangingRearState() throws Exception {
        for (var model : CameraBody.Model.values()) {
            for (boolean enabled : new boolean[]{true, false}) {
                var state = new Protocol.BodyState(-1234567, new CameraBody(model, model.battery, model.slots), enabled);
                byte[] packet = state.encode();
                assertEquals(Protocol.BODY_STATE, Protocol.opcode(packet));
                assertEquals(state, Protocol.decodeBody(packet));
                assertThrows(Protocol.ProtocolException.class, () -> Protocol.decodeBody(Arrays.copyOf(packet, 9)));
                assertThrows(Protocol.ProtocolException.class, () -> Protocol.decodeBody(Arrays.copyOf(packet, 11)));
                for (int field : new int[]{0, 1, 6, 7, 8, 9}) {
                    var invalid = packet.clone();
                    invalid[field] = 127;
                    assertThrows(Protocol.ProtocolException.class, () -> Protocol.decodeBody(invalid));
                }
            }
        }
        assertThrows(IllegalArgumentException.class, () -> new CameraBody(CameraBody.Model.MIRA_01, -1, 0));
        assertThrows(IllegalArgumentException.class, () -> new CameraBody(CameraBody.Model.MIRA_01, 48, 25));
    }
}
