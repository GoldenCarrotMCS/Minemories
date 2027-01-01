package dev.becerritoo.minemories.client;

import net.minecraft.client.Minecraft;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class ClientMedia {
    private static MediaCache disk;
    static final ExecutorService IO = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().daemon().name("MIRA cache").factory());

    private static MediaCache store(Minecraft client) {
        if (disk == null) {
            long budget = (long) MinemoriesClient.config().mediaCacheMiB << 20;
            disk = new MediaCache(client.gameDirectory.toPath().resolve("minemories-cache"), budget);
            var created = disk;
            IO.execute(() -> {
                try { created.manage(budget, false); } catch (java.io.IOException ignored) { }
            });
        }
        return disk;
    }

    static CachedMedia current(Minecraft client) {
        var cache = store(client);
        var server = client.getCurrentServer();
        String scope = null;
        if (client.player != null && (server != null || client.hasSingleplayerServer()))
            scope = client.player.getUUID() + "/" + (server == null ? "local" : "server/" + server.ip);
        return new CachedMedia(cache, cache.generation(), scope);
    }

    static CompletableFuture<MediaCache.Stats> manage(Minecraft client, int mib, boolean clear) {
        var cache = store(client);
        return CompletableFuture.supplyAsync(() -> {
            try { return cache.manage((long) mib << 20, clear); }
            catch (java.io.IOException failed) { throw new java.io.UncheckedIOException(failed); }
        }, IO);
    }
}
