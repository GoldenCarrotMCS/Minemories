package dev.becerritoo.minemories.client;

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

    private PhotoStorage() {
    }

    static CompletableFuture<Path> save(PhotoData photo) {
        return CompletableFuture.supplyAsync(() -> {
            Path directory = Minecraft.getInstance().gameDirectory.toPath().resolve("screenshots").resolve("minemories");
            try {
                Files.createDirectories(directory);
                String base = NAME.format(Instant.ofEpochMilli(photo.capturedAtEpochMillis()));
                Path image = writeUnique(directory, base, photo.pngBytes());
                Path metadata = image.resolveSibling(image.getFileName().toString().replaceFirst("\\.png$", ".json"));
                Files.writeString(metadata, metadataJson(photo), StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
                return image;
            } catch (IOException exception) {
                throw new IllegalStateException(exception.getMessage(), exception);
            }
        }, Util.ioPool());
    }

    static Path writeUnique(Path directory, String base, byte[] bytes) throws IOException {
        for (int suffix = 1; ; suffix++) {
            Path target = directory.resolve(base + (suffix == 1 ? "" : "_" + suffix) + ".png");
            try {
                return Files.write(target, bytes, StandardOpenOption.CREATE_NEW);
            } catch (FileAlreadyExistsException conflict) {
                // 同秒保存的另一个任务已经占用该名称。
            }
        }
    }

    static String metadataJson(PhotoData photo) {
        return "{\n"
                + "  \"format\": \"PNG\",\n"
                + "  \"width\": " + photo.width() + ",\n"
                + "  \"height\": " + photo.height() + ",\n"
                + "  \"capturedAtEpochMillis\": " + photo.capturedAtEpochMillis() + ",\n"
                + "  \"cameraCapture\": " + photo.cameraCapture() + "\n}";
    }
}
