package dev.becerritoo.minemories.client;

import dev.becerritoo.minemories.common.PhotoProfile;
import java.awt.image.BufferedImage;

/** 一次快门对应的不可变稀疏深度平面。 */
interface DepthPlane {
    void apply(BufferedImage image, PhotoProfile profile);
}
