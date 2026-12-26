package dev.becerritoo.minemories.client.mixin;

import com.google.gson.JsonParser;
import dev.becerritoo.minemories.client.GlReadBuffer;
import java.io.InputStreamReader;
import java.lang.classfile.ClassFile;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.reflect.AccessFlag;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL;
import org.lwjgl.sdl.SDLError;

import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.opengl.GL33C.*;
import static org.lwjgl.sdl.SDLInit.*;
import static org.lwjgl.sdl.SDLVideo.*;

class GlReadBufferTest {
    @Test void registeredMixinsDoNotMergeNonPrivateStaticHelpers() throws Exception {
        // dev.53 的普通静态方法即使标记了 @Unique 也会在启动时被 Mixin 拒绝。
        try (var config = getClass().getResourceAsStream("/minemories.client.mixins.json")) {
            assertNotNull(config);
            var json = JsonParser.parseReader(new InputStreamReader(config, StandardCharsets.UTF_8)).getAsJsonObject();
            String prefix = "/" + json.get("package").getAsString().replace('.', '/') + "/";
            boolean checkedReadBuffer = false;
            for (var entry : json.getAsJsonArray("client")) {
                String name = entry.getAsString();
                checkedReadBuffer |= name.equals("GlReadBufferMixin");
                try (var input = getClass().getResourceAsStream(prefix + name + ".class")) {
                    assertNotNull(input, name);
                    for (var method : ClassFile.of().parse(input.readAllBytes()).methods()) {
                        var flags = method.flags();
                        if (flags.has(AccessFlag.STATIC) && !method.methodName().equalsString("<clinit>")
                                && !flags.has(AccessFlag.SYNTHETIC)) {
                            assertTrue(flags.has(AccessFlag.PRIVATE), name + "." + method.methodName().stringValue());
                        }
                    }
                }
            }
            assertTrue(checkedReadBuffer);
        }
    }

    @Test void readPixelsStillRunsBeforeThePrivateFramebufferIsUnbound() throws Exception {
        // 单元测试没有启动 Mixin。直接校验游戏 jar 中目标重载和注入位置的调用顺序。
        try (var input = getClass().getResourceAsStream("/com/mojang/renderpearl/backend/opengl/GlCommandEncoder.class")) {
            assertNotNull(input);
            var target = ClassFile.of().parse(input.readAllBytes()).methods().stream()
                    .filter(m -> m.methodName().equalsString("copyTextureToBuffer")
                            && m.methodType().equalsString("(Lcom/mojang/renderpearl/api/textures/GpuTexture;"
                            + "Lcom/mojang/renderpearl/api/buffers/GpuBuffer;JLjava/lang/Runnable;IIIII)V"))
                    .findFirst().orElseThrow();
            var calls = target.code().orElseThrow().elementStream()
                    .filter(InvokeInstruction.class::isInstance).map(InvokeInstruction.class::cast)
                    .map(i -> i.name().stringValue() + i.type().stringValue())
                    .filter(s -> s.startsWith("_glReadBuffer(") || s.startsWith("_readPixels(")
                            || s.startsWith("_glBindFramebuffer(")).toList();
            assertEquals(List.of("_glReadBuffer(I)V", "_readPixels(IIIIIIJ)V", "_glBindFramebuffer(II)V"), calls);
        }
    }

    @Test void sharedFramebufferCanReadColorAfterDepth() {
        assertTrue(SDL_Init(SDL_INIT_VIDEO), SDLError::SDL_GetError);
        long window = 0, context = 0;
        try {
            SDL_GL_SetAttribute(SDL_GL_CONTEXT_MAJOR_VERSION, 3);
            SDL_GL_SetAttribute(SDL_GL_CONTEXT_MINOR_VERSION, 3);
            SDL_GL_SetAttribute(SDL_GL_CONTEXT_PROFILE_MASK, SDL_GL_CONTEXT_PROFILE_CORE);
            window = SDL_CreateWindow("Readback", 16, 16, SDL_WINDOW_OPENGL | SDL_WINDOW_HIDDEN);
            assertNotEquals(0L, window, SDLError::SDL_GetError);
            context = SDL_GL_CreateContext(window);
            assertNotEquals(0L, context, SDLError::SDL_GetError);
            GL.createCapabilities();
            int fbo = glGenFramebuffers();
            glBindFramebuffer(GL_FRAMEBUFFER, fbo);
            int depth = attach(GL_DEPTH_ATTACHMENT, GL_DEPTH_COMPONENT32F);
            glDrawBuffer(GL_NONE);
            glReadBuffer(GL_NONE);
            glClearDepth(.25);
            glClear(GL_DEPTH_BUFFER_BIT);
            float[] sample = new float[1];
            glReadPixels(0, 0, 1, 1, GL_DEPTH_COMPONENT, GL_FLOAT, sample);
            assertEquals(.25f, sample[0]);
            assertEquals(GL_NONE, glGetInteger(GL_READ_BUFFER));
            GlReadBuffer.afterRead(true);
            glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_RENDERBUFFER, 0);
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glBindFramebuffer(GL_FRAMEBUFFER, fbo);
            int color = attach(GL_COLOR_ATTACHMENT0, GL_RGBA8);
            glDrawBuffer(GL_COLOR_ATTACHMENT0);
            assertEquals(GL_COLOR_ATTACHMENT0, glGetInteger(GL_READ_BUFFER));
            glClearColor(1, 0, 1, 1);
            glClear(GL_COLOR_BUFFER_BIT);
            var pixel = ByteBuffer.allocateDirect(4);
            glReadPixels(0, 0, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, pixel);
            assertEquals(GL_NO_ERROR, glGetError());
            assertEquals(0xff00ffff, pixel.getInt(0));
            glReadBuffer(GL_NONE);
            GlReadBuffer.afterRead(false);
            assertEquals(GL_NONE, glGetInteger(GL_READ_BUFFER));
            glDeleteFramebuffers(fbo);
            glDeleteRenderbuffers(depth);
            glDeleteRenderbuffers(color);
        } finally {
            GL.setCapabilities(null);
            if (context != 0) SDL_GL_DestroyContext(context);
            if (window != 0) SDL_DestroyWindow(window);
            SDL_Quit();
        }
    }

    private static int attach(int slot, int format) {
        int buffer = glGenRenderbuffers();
        glBindRenderbuffer(GL_RENDERBUFFER, buffer);
        glRenderbufferStorage(GL_RENDERBUFFER, format, 1, 1);
        glFramebufferRenderbuffer(GL_FRAMEBUFFER, slot, GL_RENDERBUFFER, buffer);
        return buffer;
    }
}
