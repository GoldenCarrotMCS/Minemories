package dev.becerritoo.minemories.client;

/** 同一次快门的深度快照。按成片尺寸重建，供普通与线性底片共用。 */
interface DepthPlane {
    double[] field(int width, int height);
}
