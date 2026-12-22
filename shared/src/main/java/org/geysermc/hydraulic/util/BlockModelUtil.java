package org.geysermc.hydraulic.util;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.kyori.adventure.key.Key;
import org.geysermc.hydraulic.platform.mod.ModInfo;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Reads the raw JSON of a model file, for models creative can't parse (EG a modded model type)
 * or that carry extra fields a mod's own model type needs.
 */
public final class BlockModelUtil {
    private BlockModelUtil() {
    }

    /**
     * Gets the raw JSON of a model file, EG {@code models/block/foo/bar.json}.
     *
     * @param mod the mod that owns the resource
     * @param logger the logger to report read failures to
     * @param namespace the resource namespace
     * @param path the model's path under the models folder, EG {@code block/foo/bar}
     * @return the raw JSON, or null if the file doesn't exist or couldn't be read
     */
    @Nullable
    public static JsonObject rawModel(@NotNull ModInfo mod, @NotNull Logger logger, @NotNull String namespace, @NotNull String path) {
        Path file = mod.resolveFile("assets/" + namespace + "/models/" + path + ".json");
        if (file == null) {
            return null;
        }

        try (Reader reader = Files.newBufferedReader(file)) {
            return JsonParser.parseReader(reader).getAsJsonObject();
        } catch (Exception e) {
            logger.debug("Failed to read model {}", file, e);
            return null;
        }
    }

    /**
     * Gets the keys of every model file the mod ships under {@code assets/<namespace>/models},
     * keyed the same way creative keys them. Used to work out a mod's own model layout, EG which
     * part models it assembles its blocks from; see {@link PartModelUtil} for the naming
     * convention it relies on. Only the keys are needed, so the JSONs are not read.
     *
     * @param mod the mod that owns the resources
     * @param logger the logger to report walk failures to
     * @return the keys of the mod's model files
     */
    @NotNull
    public static Set<Key> modelKeys(@NotNull ModInfo mod, @NotNull Logger logger) {
        Set<Key> keys = new LinkedHashSet<>();
        for (Path root : mod.roots()) {
            Path modelsDir = root.resolve("assets").resolve(mod.namespace()).resolve("models");
            if (!Files.isDirectory(modelsDir)) {
                continue;
            }

            try (var stream = Files.walk(modelsDir)) {
                stream.filter(Files::isRegularFile)
                    .filter(path -> path.toString().endsWith(".json"))
                    .forEach(path -> {
                        Key key = modelKey(modelsDir, mod.namespace(), path);
                        if (key != null) {
                            keys.add(key);
                        }
                    });
            } catch (Exception e) {
                // A walk failure just means fewer models to inspect
                logger.debug("Failed to list the models under {}", modelsDir, e);
            }
        }
        return keys;
    }

    /**
     * Converts a model file path to a model key, EG {@code .../models/block/foo/bar.json}
     * becomes {@code <namespace>:block/foo/bar}.
     */
    @Nullable
    private static Key modelKey(@NotNull Path modelsDir, @NotNull String namespace, @NotNull Path file) {
        String value = modelsDir.relativize(file).toString().replace('\\', '/');
        value = value.substring(0, value.length() - ".json".length());
        try {
            return Key.key(namespace, value);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Finds the texture a modded model type points at, as creative doesn't parse the field it
     * is stored under. A mod's model type can name the field whatever it likes, so any string
     * field whose value is a textured resource path is considered, ignoring the ones that
     * clearly aren't a texture (EG a particle, a model reference, or a model type).
     * <p>
     * A texture is a namespaced path with a folder, EG {@code mymod:block/rock}, so values
     * without a folder are skipped - a model reference is {@code namespace:item/name} and a
     * model type is {@code namespace:name}, neither of which has the folder structure a
     * texture lives under. A model reference under a folder, EG {@code mymod:item/foo}, still
     * parses as a path, so callers must only use this on models known to be texture-only (EG
     * the element-less models a mod assembles from part models), where any remaining namespaced
     * path is the texture.
     *
     * @param mod the mod that owns the texture
     * @param json the model JSON
     * @return the texture location, or null if the model has none
     */
    @Nullable
    public static String textureField(@NotNull ModInfo mod, @Nullable JsonObject json) {
        if (json == null) {
            return null;
        }

        for (var entry : json.entrySet()) {
            // Particles live under their own field and are never the block's texture
            if (entry.getKey().equals("particle")) {
                continue;
            }

            JsonElement value = entry.getValue();
            if (!value.isJsonPrimitive()) {
                continue;
            }

            String location = value.getAsString();
            // A texture is a namespaced path like block/rock, while a model type is just
            // namespace:name, so require a folder and skip the minecraft namespace. A model
            // reference such as item/foo has a folder too, so this must only run on models
            // known to be texture-only, see the javadoc
            if (!location.contains(":") || !location.substring(location.indexOf(':') + 1).contains("/") || location.startsWith("minecraft:")) {
                continue;
            }

            // The field could still be some other modded reference, EG to an inventory model,
            // so only accept it if the texture it names actually exists in the mod
            Path texture = mod.resolveFile("assets/" + location.substring(0, location.indexOf(':')) + "/textures/" + location.substring(location.indexOf(':') + 1) + ".png");
            if (texture == null) {
                continue;
            }

            return location;
        }

        return null;
    }
}