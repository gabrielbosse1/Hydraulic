package org.geysermc.hydraulic.util;

import net.kyori.adventure.key.Key;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Works out the Bedrock geometry name a block or item model is written to.
 * <p>
 * The pack converter names a geometry after the model key's path segment after the last slash,
 * EG {@code block/foo} becomes {@code foo}. Mods that nest their models in folders often reuse
 * that last segment - EG {@code block/elevator_contact/block} and {@code block/basin/block} both
 * end in {@code block} - so the converter would write every one of them to the same geometry and
 * keep only the first, leaving the rest invisible. To stop that, a model whose last segment is
 * shared with another model in the same namespace gets a name that also carries its folder, EG
 * {@code elevator_contact_block}, while models with a unique segment keep the plain name.
 * <p>
 * The converter and the code that points a block at its geometry must agree on the name, so the
 * rule lives here and both call into it. The folder-prefixed name is worked out from the model key
 * alone, so any caller that has seen the same set of model keys reaches the same result.
 */
public final class GeometryNaming {
    private GeometryNaming() {
    }

    /**
     * Builds the set of last path segments that more than one model in the namespace uses, EG the
     * {@code block} and {@code item} segments Create reuses across its nested model folders. Call
     * this with every model key the mod ships so the result matches what the converter sees.
     *
     * @param modelKeys every model key in the namespace
     * @return the last segments that are not unique
     */
    @NotNull
    public static Set<String> sharedSegments(@NotNull Collection<Key> modelKeys) {
        Map<String, Integer> counts = new HashMap<>();
        for (Key key : modelKeys) {
            String segment = segment(key);
            if (segment != null) {
                counts.merge(segment, 1, Integer::sum);
            }
        }

        Set<String> shared = new HashSet<>();
        for (Map.Entry<String, Integer> entry : counts.entrySet()) {
            if (entry.getValue() > 1) {
                shared.add(entry.getKey());
            }
        }

        return shared;
    }

    /**
     * Gets the Bedrock geometry name for a model, prefixing the folder when the model's last
     * segment is shared with another model so the geometry does not collide. See the class comment.
     *
     * @param modelKey the model key
     * @param sharedSegments the shared last segments, see {@link #sharedSegments}
     * @return the geometry name segment, EG {@code foo} or {@code elevator_contact_block}
     */
    @NotNull
    public static String geometrySegment(@NotNull Key modelKey, @NotNull Set<String> sharedSegments) {
        String value = modelKey.value();
        int slash = value.lastIndexOf('/');
        String segment = slash == -1 ? value : value.substring(slash + 1);
        if (segment.isEmpty() || !sharedSegments.contains(segment)) {
            return segment;
        }

        // The segment is shared, so fold in the folder above it to tell the geometries apart.
        // Use everything before the last slash with the separators removed, EG block/foo/block
        // becomes foo_block, which stays unique however many models share the last segment.
        String prefix = value.substring(0, slash).replace('/', '_');
        return prefix.isEmpty() ? segment : prefix + "_" + segment;
    }

    /**
     * Gets the Bedrock geometry file a model's geometry is written to, applying the shared-segment
     * rule so nested models don't overwrite each other.
     *
     * @param modelKey the model key
     * @param sharedSegments the shared last segments, see {@link #sharedSegments}
     * @return the geometry file path, or null if the key has no path segment
     */
    public static String geometryPath(@NotNull Key modelKey, @NotNull Set<String> sharedSegments) {
        String segment = geometrySegment(modelKey, sharedSegments);
        if (segment.isEmpty()) {
            return null;
        }

        return "models/blocks/" + segment + ".json";
    }

    /**
     * Gets the last path segment of a model key, or null if it has none.
     */
    @Nullable
    private static String segment(@NotNull Key modelKey) {
        String value = modelKey.value();
        int slash = value.lastIndexOf('/');
        String segment = slash == -1 ? value : value.substring(slash + 1);
        return segment.isEmpty() ? null : segment;
    }
}