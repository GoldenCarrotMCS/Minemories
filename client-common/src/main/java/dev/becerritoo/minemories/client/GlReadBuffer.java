package dev.becerritoo.minemories.client;

import org.lwjgl.opengl.GL33C;

/** 由不同包中的 GlCommandEncoder 在解绑读取 FBO 之前调用。 */
public final class GlReadBuffer {
    private GlReadBuffer() {}

    public static void afterRead(boolean depth) {
        if (depth) GL33C.glReadBuffer(GL33C.GL_COLOR_ATTACHMENT0);
    }
}
