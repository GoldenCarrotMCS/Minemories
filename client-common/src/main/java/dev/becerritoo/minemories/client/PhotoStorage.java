package dev.becerritoo.minemories.client;

import dev.becerritoo.minemories.common.PhotoProfile;
import net.minecraft.client.Minecraft;
import net.minecraft.util.Util;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.StandardOpenOption;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.CompletableFuture;

/** 在游戏的 I/O 线程池中将原始 PNG 保存到截图子目录。 */
final class PhotoStorage {
    private static final DateTimeFormatter NAME = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH.mm.ss")
            .withZone(ZoneId.systemDefault());

    private PhotoStorage() { }

    static CompletableFuture<Path> save(PhotoData photo, PhotoData negative, PhotoProfile selected) {
        var format = photo.cameraCapture() ? MinemoriesClient.config().localFormat : ClientConfig.LocalFormat.PNG;
        return CompletableFuture.supplyAsync(() -> {
            Path directory = Minecraft.getInstance().gameDirectory.toPath().resolve("screenshots").resolve("minemories");
            try {
                Files.createDirectories(directory);
                String base = NAME.format(Instant.ofEpochMilli(photo.capturedAtEpochMillis()));
                return export(directory, base, photo, negative, selected, format);
            } catch (IOException exception) {
                throw new IllegalStateException(exception.getMessage(), exception);
            }
        }, Util.ioPool());
    }

    // 同组文件共用一个名字。先写临时文件，发生重名时只撤回本次创建的文件。
    static synchronized Path export(Path dir, String base, PhotoData photo, PhotoData source,
                                    PhotoProfile selected, ClientConfig.LocalFormat format) throws IOException {
        if (!photo.cameraCapture()) format = ClientConfig.LocalFormat.PNG;
        var staged = new java.util.LinkedHashMap<String, Path>();
        try {
            if (format != ClientConfig.LocalFormat.PNG) {
                var raw = Files.createTempFile(dir, ".mira-", ".tmp");
                staged.put(".dng", raw);
                try (var out = new java.io.BufferedOutputStream(Files.newOutputStream(raw))) {
                    LinearDng.write(out, source);
                }
            }
            if (format != ClientConfig.LocalFormat.DNG) {
                var png = Files.createTempFile(dir, ".mira-", ".tmp");
                staged.put(".png", png);
                Files.write(png, photo.pngBytes());
            }
            var json = Files.createTempFile(dir, ".mira-", ".tmp");
            staged.put(".json", json);
            Files.writeString(json, metadataJson(photo, selected, format), StandardCharsets.UTF_8);
            for (int suffix = 1; ; suffix++) {
                String name = base + (suffix == 1 ? "" : "_" + suffix);
                var targets = staged.keySet().stream().map(ext -> dir.resolve(name + ext)).toList();
                if (targets.stream().anyMatch(Files::exists)) continue;
                int moved = 0;
                try {
                    for (var temp : staged.values()) {
                        Files.move(temp, targets.get(moved));
                        moved++;
                    }
                    return targets.get(0);
                } catch (IOException failure) {
                    for (int i = 0; i < moved; i++) Files.deleteIfExists(targets.get(i));
                    throw failure;
                }
            }
        } finally {
            for (var temp : staged.values()) Files.deleteIfExists(temp);
        }
    }

    static Path writeUnique(Path directory, String base, byte[] bytes) throws IOException {
        for (int suffix = 1; ; suffix++) {
            Path target = directory.resolve(base + (suffix == 1 ? "" : "_" + suffix) + ".png");
            try { return Files.write(target, bytes, StandardOpenOption.CREATE_NEW); }
            catch (FileAlreadyExistsException conflict) { }
        }
    }

    static String metadataJson(PhotoData photo, PhotoProfile selected) {
        return metadataJson(photo, selected, ClientConfig.LocalFormat.PNG);
    }

    private static String metadataJson(PhotoData photo, PhotoProfile selected, ClientConfig.LocalFormat format) {
        return "{\n"
                + "  \"format\": \"" + format.label + "\",\n"
                + "  \"width\": " + photo.width() + ",\n"
                + "  \"height\": " + photo.height() + ",\n"
                + "  \"capturedAtEpochMillis\": " + photo.capturedAtEpochMillis() + ",\n"
                + "  \"cameraCapture\": " + photo.cameraCapture() + ",\n"
                + (photo.exposure() == null ? "" : "  \"frames\": " + photo.exposure().frames() + ",\n"
                    + "  \"durationMs\": " + photo.exposure().millis() + ",\n"
                    + "  \"drive\": \"" + photo.shot().drive() + "\",\n"
                    + "  \"aeLockEV\": " + photo.shot().aeLock() + ",\n"
                    + "  \"linearUnity\": " + photo.exposure().white() + ",\n"
                    + "  \"focusUV\": [" + photo.shot().u() + "," + photo.shot().v() + "],\n")
                + "  \"filmProcess\": \"" + photo.process() + "\",\n"
                + "  \"profile\": " + profileJson(photo.profile()) + ",\n"
                + "  \"developed\": " + profileJson(selected) + "\n}";
    }

    private static String profileJson(PhotoProfile profile) {
        var optics = profile.optics();
        return "{\"lens\":\"" + profile.lens().name() + "\",\"mm\":" + optics.mm()
                + ",\"mode\":\"" + optics.mode() + "\",\"aperture\":" + optics.aperture()
                + ",\"shutter\":" + optics.shutter() + ",\"iso\":" + optics.iso()
                + ",\"stock\":\"" + profile.stock() + "\",\"meter\":\"" + profile.settings().meter() + "\""
                + ",\"fNumber\":\"" + optics.fNumber() + "\",\"shutterDenominator\":" + optics.denominator()
                + ",\"isoValue\":" + (100 << optics.iso()) + ",\"handHeldSpeed\":" + optics.handHeldSpeed()
                + ",\"hyperfocalMeters\":" + optics.depthRange(profile.settings().meters()).hyperfocal()
                + ",\"focusDm\":" + (profile.settings().focus() == dev.becerritoo.minemories.common.CaptureSettings.Focus.AFC
                        ? "null" : Integer.toString(profile.settings().distance()))
                + ",\"focus\":\"" + profile.settings().focus() + "\",\"kelvin\":"
                + profile.settings().kelvin() + ",\"evStops\":" + profile.ev() / 2.0
                + ",\"warmth\":" + profile.warmth() + ",\"grain\":" + profile.grain()
                + ",\"vignette\":" + profile.vignette() + "}";
    }
}
