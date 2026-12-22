package org.geysermc.hydraulic.util;

import com.google.common.hash.Hashing;
import com.google.common.hash.HashingOutputStream;
import com.mojang.logging.LogUtils;
import net.kyori.adventure.key.Key;
import org.geysermc.hydraulic.Constants;
import org.geysermc.pack.converter.type.model.ModelStitcher;
import org.geysermc.pack.converter.util.JsonMappings;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import team.unnamed.creative.model.Model;
import team.unnamed.creative.model.ModelTexture;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * Utility class for packs.
 */
public class PackUtil {
    protected static final Logger LOGGER = LogUtils.getLogger();

    public static String getTextureName(@NotNull String modelName) {
        // TODO Sometimes things end up in the minecraft namespace when they shouldn't.
        //      We should look at the current mods resources to see if we find a match there first
        //      EG: betternether:wall_mushroom_red refrencing both mushroom_red_new (its own) and mushroom_block_inside (mc)
        if (modelName.startsWith(Key.MINECRAFT_NAMESPACE)) {
            String modelValue = modelName.split(":")[1];

            // Need to use the Bedrock value for vanilla textures
            JsonMappings mappings = JsonMappings.getMapping("textures");
            if (mappings != null) {
                String output = mappings.map(modelValue).getFirst();

                String value = output.substring(output.indexOf("/") + 1);

                if (modelValue.equals(output)) {
                    return value;
                }

                return Constants.MOD_ID + ":" + output;
            }

            return modelValue.substring(modelValue.indexOf("/") + 1);
        }

        return modelName.replace("block/", "").replace("item/", "");
    }

    /**
     * Gets the terrain atlas id of a Java block texture, EG {@code mymod:block/rock} becomes {@code mymod:rock}.
     *
     * @param texture the Java texture
     * @return the terrain atlas id
     */
    @NotNull
    public static String blockTextureId(@NotNull Key texture) {
        return texture.namespace() + ":" + blockTexturePath(texture);
    }

    /**
     * Gets where a Java block texture from the given mod is written to in the Bedrock pack.
     *
     * @param modId the mod id
     * @param texture the Java texture
     * @return the path in the Bedrock pack, without the extension
     */
    @NotNull
    public static String blockTextureLocation(@NotNull String modId, @NotNull Key texture) {
        String location = String.format(Constants.BEDROCK_TEXTURE_LOCATION, "blocks/" + modId + "/" + blockTexturePath(texture));
        return shortenTexturePath(location).replace(".png", "");
    }

    /**
     * Shortens a Bedrock pack texture file path that Bedrock clients can't read, EG one from a mod
     * with deeply nested textures. Everything below the mod's texture folder is replaced by a hash
     * of the full path, so the result stays under the length limit however long the original path
     * is, and the same texture location always maps to the same Bedrock path, which keeps
     * cross-mod texture references resolving to the shortened path.
     *
     * @param location the full path in the Bedrock pack, with extension
     * @return the path, shortened if it was too long
     */
    @NotNull
    public static String shortenTexturePath(@NotNull String location) {
        if (location.length() < Constants.BEDROCK_MAX_TEXTURE_PATH_LENGTH) {
            return location;
        }

        // The path is textures/<dir>/<modId>/<rest>; keep the first three segments and hash the rest
        int dirEnd = location.indexOf('/', "textures/".length());
        int modEnd = location.indexOf('/', dirEnd + 1);
        if (dirEnd < 0 || modEnd < 0) {
            return location;
        }

        String hash = Hashing.murmur3_128().hashString(location, StandardCharsets.UTF_8).toString();
        return location.substring(0, modEnd) + "/" + hash + ".png";
    }

    private static String blockTexturePath(@NotNull Key texture) {
        return texture.value().replace("block/", "").replace(".png", "");
    }

    /**
     * Walks the parent chain of the given model upwards using the given provider.
     *
     * @param provider the provider to resolve parent models with
     * @param model the model to walk the parents of
     * @return the model and its parents
     */
    @NotNull
    public static List<Key> modelParents(@NotNull ModelStitcher.Provider provider, @NotNull Model model) {
        List<Key> keys = new ArrayList<>();
        keys.add(model.key());

        // A modded pack can have a parent cycle, so stop once a parent has been seen already
        Set<Key> seen = new HashSet<>(keys);
        Model current = model;
        Key parentKey;
        while ((parentKey = current.parent()) != null) {
            if (!seen.add(parentKey)) {
                break;
            }
            keys.add(parentKey);

            Model parent = provider.model(parentKey);
            if (parent == null) {
                break; // e.g. builtin/generated, which has no model file
            }

            current = parent;
        }

        return keys;
    }

    /**
     * The mod's pack UUID, derived from the hash of its content, see {@link #getModContentHash}.
     *
     * @param modRoots the mod's resource roots
     * @return the pack UUID
     */
    public static UUID getModUUID(@NotNull Collection<Path> modRoots) {
        return UUID.nameUUIDFromBytes(getModContentHash(modRoots));
    }

    /**
     * The mod's pack UUID and content version, derived from one walk of the mod's roots, so
     * callers that need both don't hash the mod's files twice. Bedrock caches resource packs
     * by uuid + version and never re-downloads a pack whose version never changed, so a static
     * version means clients keep reusing a stale cached copy even after the pack was fixed;
     * deriving the version from the mod's contents busts the cache whenever the mod changes.
     * The UUID keeps its existing scheme (a hash of the mod roots alone), so folding the
     * version into the UUID instead would orphan every client's cached pack on upgrade.
     *
     * @param modRoots the mod's resource roots
     * @param extraRoots additional roots to fold into the version's hash, EG Hydraulic's own,
     *                   so a converter update also busts the cache
     * @return the pack UUID and a non-negative version array for the Bedrock manifest
     */
    @NotNull
    public static ModPackIds getModPackIds(@NotNull Collection<Path> modRoots, @NotNull Collection<Path> extraRoots) {
        // One walk feeds two hashers: the UUID hashes the mod roots alone, keeping its existing
        // scheme, while the version also folds in the extra roots
        HashingOutputStream uuidHasher = new HashingOutputStream(Hashing.murmur3_128(), OutputStream.nullOutputStream());
        HashingOutputStream versionHasher = new HashingOutputStream(Hashing.murmur3_128(), OutputStream.nullOutputStream());
        try (Stream<Path> stream = Stream.concat(modRoots.parallelStream(), extraRoots.parallelStream())) {
            stream.flatMap(IOUtil.uncheckFunction(Files::walk)).sorted().forEachOrdered(p -> {
                try {
                    byte[] path = p.toString().getBytes(StandardCharsets.UTF_8);
                    versionHasher.write(path);

                    boolean modPath = modRoots.stream().anyMatch(p::startsWith);
                    if (modPath) {
                        uuidHasher.write(path);
                    }

                    if (Files.isRegularFile(p)) {
                        Files.copy(p, versionHasher);
                        if (modPath) {
                            Files.copy(p, uuidHasher);
                        }
                    }
                } catch (IOException e) {
                    LOGGER.warn("Failed to hash {}", p, e);
                }
            });
        }

        UUID uuid = UUID.nameUUIDFromBytes(hash(uuidHasher));
        byte[] hash = hash(versionHasher);
        // 16 bit chunks so the values stay within a sane range - Bedrock parses these as ints.
        // Only 4 of the 16 hash bytes are used; the version only needs to change when the
        // content does, and a 16 bit chunk per component keeps the manifest values small
        float[] version = new float[] {
            1,
            (hash[0] & 0xFF) << 8 | (hash[1] & 0xFF),
            (hash[2] & 0xFF) << 8 | (hash[3] & 0xFF),
        };
        return new ModPackIds(uuid, version);
    }

    /**
     * Finalises the given hasher and closes it, which only declares IOException for its
     * contract; writing to a null stream can't fail, so there's nothing to recover from.
     */
    private static byte[] hash(@NotNull HashingOutputStream hos) {
        byte[] hash = hos.hash().asBytes();
        try {
            hos.close();
        } catch (IOException e) {
            LOGGER.warn("Failed to close the content hash stream", e);
        }
        return hash;
    }

    /**
     * The UUID and content version of a mod's pack.
     *
     * @param uuid the pack UUID
     * @param version the Bedrock manifest version
     */
    public record ModPackIds(@NotNull UUID uuid, @NotNull float[] version) {
    }

    /**
     * Hashes the contents of the given roots.
     *
     * @param roots the roots to hash
     * @return the hash of the roots' contents
     */
    private static byte[] getModContentHash(@NotNull Collection<Path> roots) {
        // hash() reads the hasher directly, so the stream doesn't need closing for the hash to
        // be final; close() only declares IOException for its contract, and writing to a null
        // stream can't fail, so there's nothing to recover from if it somehow did
        HashingOutputStream hos = new HashingOutputStream(Hashing.murmur3_128(), OutputStream.nullOutputStream());
        try (Stream<Path> stream = roots.parallelStream()) {
            stream.flatMap(IOUtil.uncheckFunction(Files::walk)).sorted().forEachOrdered(p -> {
                try {
                    hos.write(p.toString().getBytes(StandardCharsets.UTF_8));
                    if (Files.isRegularFile(p)) {
                        Files.copy(p, hos);
                    }
                } catch (IOException e) {
                    LOGGER.warn("Failed to hash {}", p, e);
                }
            });
        }

        return hash(hos);
    }

    /**
     * Gets the first texture layer of the given model, or null if it has no layers.
     *
     * @param model the model to get the first layer of
     * @return the first texture layer, or null
     */
    @Nullable
    public static ModelTexture firstTextureLayer(@Nullable Model model) {
        if (model == null) {
            return null;
        }

        List<ModelTexture> layers = model.textures().layers();
        return layers == null || layers.isEmpty() ? null : layers.getFirst();
    }

    /**
     * Resolves the model's texture slots to their textures, walking the model's parents the way
     * Java resolves a model's texture variables. A slot whose value references another slot is
     * followed to its texture.
     *
     * @param model the model to resolve the slots of
     * @param provider the provider to resolve parent models with
     * @return the resolved slots, keyed by slot name
     */
    @NotNull
    public static Map<String, String> resolveTextureSlots(@NotNull Model model, @NotNull ModelStitcher.Provider provider) {
        Map<String, String> slots = new LinkedHashMap<>();
        Model current = model;
        int depth = 0;
        while (current != null && depth++ < 16) {
            for (Map.Entry<String, ModelTexture> entry : current.textures().variables().entrySet()) {
                // The first model in the chain wins, like Java's inheritance
                if (slots.containsKey(entry.getKey())) {
                    continue;
                }

                String texture = textureOf(entry.getValue());
                if (texture != null) {
                    slots.put(entry.getKey(), texture);
                }
            }

            Key parent = current.parent();
            current = parent == null ? null : provider.model(parent);
        }

        // Follow slot references, EG particle -> #all -> create:block/all
        Map<String, String> resolved = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : slots.entrySet()) {
            String value = entry.getValue();
            int refDepth = 0;
            while (value.startsWith("#") && refDepth++ < 16) {
                String target = slots.get(value.substring(1));
                if (target == null || target.equals(value)) {
                    break;
                }

                value = target;
            }

            if (!value.startsWith("#")) {
                resolved.put(entry.getKey(), value);
            }
        }

        return resolved;
    }

    @Nullable
    private static String textureOf(@NotNull ModelTexture texture) {
        Object value = texture.get();
        return value instanceof Key key ? key.toString() : null;
    }
}
