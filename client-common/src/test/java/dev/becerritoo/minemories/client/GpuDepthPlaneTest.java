package dev.becerritoo.minemories.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.mojang.renderpearl.api.GpuFormat;
import java.nio.ByteBuffer;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.junit.jupiter.api.Test;

class GpuDepthPlaneTest {
    @Test
    void depthDiscontinuityKeepsTheForegroundSide() {
        assertEquals(2.0, GpuDepthPlane.chooseDepth(2, 2.1, 12, 12, 12), 1e-9);
    }

    @Test
    void allSkySamplesRemainAValidInfinitePlane() {
        assertTrue(Double.isInfinite(GpuDepthPlane.chooseDepth(
                Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY,
                Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY)));
    }

    @Test void decodeUsesShutterProjectionAndPreservesBothSidesOfSkyAndDepthEdges() {
        for (boolean zeroToOne : new boolean[]{false, true}) {
            var projection = new Matrix4f().setPerspective(1, 1, 256, 0.05f, zeroToOne);
            var snapshot = DepthProjection.from(projection, zeroToOne);
            var bytes = ByteBuffer.allocate(12 * Float.BYTES);
            for (int x = 0; x < 12; x++) {
                var clip = projection.transform(new Vector4f(0, 0, x < 10 ? -30 : -2, 1));
                float ndc = clip.z / clip.w;
                bytes.putFloat(x < 4 ? 0 : zeroToOne ? ndc : (ndc + 1) / 2);
            }
            projection.identity(); // 回调执行前用户已经离开原机位
            var plane = GpuDepthPlane.decode(bytes.flip(), 12, 1, 3, 1, GpuFormat.D32_FLOAT, snapshot);
            assertTrue(Double.isInfinite(plane.reconstruct(0, 0, 3, 1)));
            assertEquals(30, plane.reconstruct(1, 0, 3, 1), 0.002);
            assertEquals(2, plane.reconstruct(2, 0, 3, 1), 0.001);
            assertThrows(IllegalArgumentException.class, () -> snapshot.meters(Double.NaN));
        }
    }
}
