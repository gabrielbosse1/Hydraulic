package org.geysermc.hydraulic.pack;

import com.google.common.util.concurrent.ThreadFactoryBuilder;
import com.google.gson.Gson;
import com.mojang.logging.LogUtils;
import org.geysermc.event.PostOrder;
import org.geysermc.event.subscribe.Subscribe;
import org.geysermc.geyser.api.event.lifecycle.GeyserDefineResourcePacksEvent;
import org.geysermc.geyser.api.pack.PackCodec;
import org.geysermc.geyser.api.pack.ResourcePack;
import org.geysermc.geyser.api.pack.option.PriorityOption;
import org.geysermc.hydraulic.Constants;
import org.geysermc.hydraulic.HydraulicImpl;
import org.geysermc.hydraulic.platform.mod.ModInfo;
import org.geysermc.hydraulic.util.PackUtil;
import org.geysermc.pack.bedrock.resource.Manifest;
import org.slf4j.Logger;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.ZipFile;

/**
 * Listens for events related to packs.
 */
public class PackListener {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Gson GSON = new Gson();
    private static final ExecutorService THREAD_POOL;

    private final HydraulicImpl hydraulic;
    private final PackManager manager;

    /**
     * Conversions started during server startup, keyed by mod id. They are all waited for before
     * the pack event fires, so every pack is guaranteed to be on disk by the time it is registered.
     */
    private final Map<String, CompletableFuture<Boolean>> conversions = new HashMap<>();

    static {
        THREAD_POOL = Executors.newFixedThreadPool(
            Math.max(1, Runtime.getRuntime().availableProcessors() * 3 / 8),
            new ThreadFactoryBuilder()
                .setNameFormat(Constants.MOD_NAME + " Conversion Thread #%d")
                .setUncaughtExceptionHandler((thread, throwable) -> LOGGER.error("Uncaught exception in thread {}", thread.getName(), throwable))
                .build()
        );
    }

    public PackListener(HydraulicImpl hydraulic, PackManager manager) {
        this.hydraulic = hydraulic;
        this.manager = manager;

        hydraulic.registerServerStop(server -> {
            THREAD_POOL.shutdown(); // Prevents the server from locking up on stop
        });
    }

    /**
     * Starts converting the packs that need it, off the server thread, then waits for every
     * conversion to finish before returning. This runs during server startup - before the world is
     * loaded and before the server watchdog starts ticking - so blocking here is safe, unlike on
     * the pack event which fires after the server is already running. Waiting guarantees that every
     * pack is written to disk before Geyser asks for it, so no pack is ever sent half-converted or
     * skipped because it was still in progress.
     *
     * @return the number of packs that were started
     */
    public int startConversions() {
        // Check if hydraulic has updated since the last pack conversion
        // This is so we can regenerate packs on update in case the pack generation logic has changed
        ModInfo hydraulicMod = this.hydraulic.mod(Constants.MOD_ID);
        boolean hydraulicUpdated = checkNeedsConversion(hydraulicMod, this.hydraulic.modStorage(hydraulicMod).pack());

        if (hydraulicUpdated) {
            LOGGER.info("Hydraulic has updated since the last pack conversion, regenerating all packs!");
        }

        int started = 0;
        for (ModInfo mod : this.hydraulic.mods()) {
            if (this.manager.shouldIgnoreMod(mod)) {
                continue;
            }

            // Ignore generated mods
            if (mod.id().startsWith("generated_")) {
                continue;
            }

            Path packPath = this.hydraulic.modStorage(mod).pack();
            if (this.hydraulic.isDev() || hydraulicUpdated || checkNeedsConversion(mod, packPath)) {
                this.conversions.put(mod.id(), CompletableFuture.supplyAsync(() -> {
                    LOGGER.info("Converting pack for mod {}", mod.id());
                    try {
                        return this.manager.createPack(mod, packPath);
                    } catch (Throwable t) {
                        LOGGER.error("Failed to convert pack for mod {}", mod.id(), t);
                        return false;
                    }
                }, THREAD_POOL));
                started++;
            }
        }

        if (started > 0) {
            LOGGER.info("Started converting {} packs", started);
        }

        // Wait for every conversion to finish before the pack event fires. This runs before the
        // watchdog starts, so it is safe to block here even though conversions can take a while.
        awaitConversions();
        return started;
    }

    /**
     * Waits for all in-flight conversions to finish. Individual failures are logged by the
     * conversion itself and simply leave that pack unregistered; one failing pack must not stop the
     * others from being registered.
     */
    private void awaitConversions() {
        if (this.conversions.isEmpty()) {
            return;
        }

        long start = System.nanoTime();
        for (Map.Entry<String, CompletableFuture<Boolean>> entry : this.conversions.entrySet()) {
            try {
                entry.getValue().join();
            } catch (Throwable t) {
                LOGGER.error("Failed to convert pack for mod {}", entry.getKey(), t);
            }
        }

        long millis = (System.nanoTime() - start) / 1_000_000L;
        LOGGER.info("All pack conversions finished in {} ms", millis);
    }

    @Subscribe(postOrder = PostOrder.LATE)
    public void onLoadResourcePacks(GeyserDefineResourcePacksEvent event) {
        // Go over all mods and register their pack. Conversions are awaited in startConversions,
        // which runs during server startup before this event fires, so every pack that needs one is
        // already on disk by now and can be registered without blocking.
        for (ModInfo mod : this.hydraulic.mods()) {
            if (this.manager.shouldIgnoreMod(mod)) {
                continue;
            }

            // Ignore generated mods
            if (mod.id().startsWith("generated_")) {
                continue;
            }

            Path packPath = this.hydraulic.modStorage(mod).pack();
            if (!Files.isRegularFile(packPath)) {
                // No pack on disk - either it has no resources or its conversion failed, which was
                // already logged; there is nothing to register for it
                continue;
            }

            LOGGER.info("Registering pack for mod {}", mod.id());
            event.register(ResourcePack.create(PackCodec.path(packPath)), PriorityOption.NORMAL);
        }
    }

    /**
     * Checks if the pack needs to be converted based on the generated UUID.
     * This allows pack regeneration if the mod file has changed.
     *
     * @param mod The mod to check.
     * @param packPath The path to the pack.
     * @return {@code true} if the pack needs to be converted.
     */
    private boolean checkNeedsConversion(ModInfo mod, Path packPath) {
        // Read the uuid from the pack manifest
        String packUUID;
        float[] packVersion;
        try (
            ZipFile zip = new ZipFile(packPath.toFile());
            InputStream inputStream = zip.getInputStream(zip.getEntry("manifest.json"));
            InputStreamReader inputStreamReader = new InputStreamReader(inputStream)
        ) {
            Manifest manifest = GSON.fromJson(inputStreamReader, Manifest.class);
            packUUID = manifest.header().uuid();
            packVersion = manifest.header().version();
        } catch (IOException e) {
            return true;
        }

        // Also regenerate if the version differs - the version is derived from the mod's
        // content, so a mismatch means the mod's content changed since the pack was built
        PackUtil.ModPackIds expected = PackUtil.getModPackIds(mod.roots(), this.hydraulic.mod(Constants.MOD_ID).roots());
        return !expected.uuid().toString().equals(packUUID) || !Arrays.equals(packVersion, expected.version());
    }
}
