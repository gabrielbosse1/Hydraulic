package org.geysermc.hydraulic.block;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import team.unnamed.creative.base.Vector3Float;
import team.unnamed.creative.model.ItemTransform;
import team.unnamed.creative.model.Model;

import java.util.Map;

/**
 * Writes Java model display transforms into the block geometry, so the item form of a block
 * matches the orientation Java uses in the inventory and in hand.
 * <p>
 * Bedrock 1.21.30 changed the default {@code gui} {@code item_display_transforms} rotation from
 * {@code [30, 225, 0]} to {@code [30, 45, 0]}, so a geometry that doesn't set the field itself
 * renders facing the wrong way in the inventory. Java's {@code display} section holds the same
 * values in the same units, so it can be copied across; writing it makes Bedrock match Java
 * regardless of the client's own defaults.
 */
public final class ItemDisplayTransforms {
    private ItemDisplayTransforms() {
    }

    /**
     * Builds the {@code item_display_transforms} object for a model's Java display, or null if
     * the model has no display to copy.
     *
     * @param model the stitched model
     * @return the item display transforms, or null if there are none
     */
    @Nullable
    public static JsonObject create(@NotNull Model model) {
        Map<ItemTransform.Type, ItemTransform> display = model.display();
        if (display == null || display.isEmpty()) {
            return null;
        }

        JsonObject transforms = new JsonObject();
        for (Map.Entry<ItemTransform.Type, ItemTransform> entry : display.entrySet()) {
            String context = context(entry.getKey());
            if (context == null) {
                continue;
            }

            ItemTransform transform = entry.getValue();
            JsonObject transformJson = new JsonObject();
            transformJson.add("translation", array(transform.translation()));
            transformJson.add("rotation", array(transform.rotation()));
            transformJson.add("scale", array(transform.scale()));
            transforms.add(context, transformJson);
        }

        return transforms.isEmpty() ? null : transforms;
    }

    /**
     * Maps a Java display type onto its Bedrock item display transform context.
     *
     * @param type the Java display type
     * @return the Bedrock context, or null if Bedrock has no equivalent
     */
    @Nullable
    private static String context(@NotNull ItemTransform.Type type) {
        return switch (type) {
            case GUI -> "gui";
            case THIRDPERSON_RIGHTHAND -> "thirdperson_righthand";
            case THIRDPERSON_LEFTHAND -> "thirdperson_lefthand";
            case FIRSTPERSON_RIGHTHAND -> "firstperson_righthand";
            case FIRSTPERSON_LEFTHAND -> "firstperson_lefthand";
            case GROUND -> "ground";
            case FIXED -> "fixed";
            case HEAD -> "head";
            // The geometry schema's valid contexts don't include shelf, so a transform under
            // this key fails validation and Bedrock drops the whole geometry, taking the
            // block's world rendering with it; only the shelf display would have used it
            case ON_SHELF -> null;
        };
    }

    private static JsonArray array(@NotNull Vector3Float vector) {
        float[] values = vector.toArray();
        JsonArray array = new JsonArray();
        for (float value : values) {
            array.add(value);
        }
        return array;
    }
}