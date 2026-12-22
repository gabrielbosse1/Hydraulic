package org.geysermc.hydraulic.pack;

import org.geysermc.pack.converter.PackConverter;
import org.geysermc.pack.converter.PackageHandler;
import org.geysermc.pack.converter.util.LogListener;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.stream.Stream;
import java.util.zip.ZipFile;

// TODO Probably just do an empty pack check in PackConverter?
/**
 * Packs the pack into a zip file unless its empty.
 * <p>
 * Passes over to {@link PackageHandler#ZIP} after its finished its checks.
 * <p>
 * The zip is written to a temporary file next to the output and then moved into place, so a
 * crash mid-write can't leave a truncated zip that later runs would happily load.
 */
public class PackPackager implements PackageHandler {
    @Override
    public void pack(@NotNull PackConverter converter, @NotNull Path path, @NotNull Path outputPath, @NotNull LogListener logger) throws IOException {
        boolean notEmptyPack = true;
        try (Stream<Path> walker = Files.walk(path)) {
            // Check if there is a file other than manifest.json and pack_icon.png
            notEmptyPack = walker.filter(Files::isRegularFile).anyMatch(filePath -> !(filePath.getFileName().toString().equals("manifest.json") || filePath.getFileName().toString().equals("pack_icon.png")));
        } catch (IOException ignored) {
        }

        // Ignore empty packs
        if (!notEmptyPack) {
            return;
        }

        // Write to a temp file and move it into place once the zip is complete and readable, so
        // an interrupted write leaves the previous pack (or nothing) instead of a corrupt zip
        Path tempPath = outputPath.resolveSibling(outputPath.getFileName() + ".tmp");
        try {
            PackageHandler.ZIP.pack(converter, path, tempPath, logger);

            try (ZipFile zip = new ZipFile(tempPath.toFile())) {
                // Opening the zip validates the central directory; an empty result would mean the
                // zip is readable but has no entries, which is no better than a corrupt one
                if (zip.size() == 0) {
                    logger.error("Refusing to register an empty pack for " + outputPath);
                    return;
                }
            }

            try {
                Files.move(tempPath, outputPath, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException e) {
                // Not all file systems support atomic moves; a plain replace is still an improvement
                Files.move(tempPath, outputPath, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tempPath);
        }
    }
}
