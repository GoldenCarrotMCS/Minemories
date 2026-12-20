package dev.becerritoo.minemories.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class GpuDepthPlaneTest {
    @Test
    void depthDiscontinuityKeepsTheForegroundSide() {
        assertEquals(2.0, GpuDepthPlane.chooseDepth(new double[] {2, 2.1, 12, 12, 12}), 1e-9);
    }

    @Test
    void allSkySamplesRemainAValidInfinitePlane() {
        assertTrue(Double.isInfinite(GpuDepthPlane.chooseDepth(new double[] {
                Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY,
                Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY,
                Double.POSITIVE_INFINITY
        })));
    }
}
