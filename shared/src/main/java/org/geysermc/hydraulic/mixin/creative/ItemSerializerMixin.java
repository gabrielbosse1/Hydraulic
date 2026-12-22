package org.geysermc.hydraulic.mixin.creative;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import net.kyori.adventure.key.Key;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import team.unnamed.creative.item.ItemModel;
import team.unnamed.creative.serialize.minecraft.item.ItemSerializer;

import java.util.ArrayList;
import java.util.List;

/**
 * The game looks up item model types in a registry of codecs, so a mod can add its own
 * type and Minecraft bakes it through the mod's own code. Creative instead hardcodes the
 * vanilla types and throws for anything else, which drops the whole item. Re-shape such
 * models into a plain model reference so the item survives;
 * {@link org.geysermc.hydraulic.item.ItemPackModule} then works out whether it's a 2D icon
 * or a 3D model like the game does. A reference carries no tints, so any tints the modded
 * type carried are dropped by the re-shape - an untinted icon beats no icon.
 * <p>
 * The modded parts creative can't parse are nested inside vanilla types too - a modded
 * tint source in a {@code minecraft:model}, a modded special render in a
 * {@code minecraft:special}, a modded condition or dispatch property - so those are
 * stripped, reshaped, or reduced to their static fallback rather than left to throw and
 * take the whole item definition with them.
 */
@Mixin(value = ItemSerializer.class, remap = false)
public abstract class ItemSerializerMixin {
    @Inject(
        method = "deserializeItemModel(Lcom/google/gson/JsonElement;)Lteam/unnamed/creative/item/ItemModel;",
        at = @At("HEAD"),
        cancellable = true
    )
    private void deserializeItemModel(JsonElement jsonElement, CallbackInfoReturnable<ItemModel> cir) {
        if (!(jsonElement instanceof JsonObject jsonObject)) {
            return;
        }

        // Replace any node creative can't parse with a static reference wherever it appears in
        // the tree, so a modded select nested inside a vanilla condition doesn't take the whole
        // item definition with it when creative reads the children
        sanitize(jsonObject);

        JsonElement type = jsonObject.get("type");
        if (type == null || !type.isJsonPrimitive()) {
            return;
        }

        String typeString = type.getAsString();

        // A select model keyed off a modded property can't be parsed either. Its cases are
        // only worth having if they parse, which a modded property's cases never do since
        // the property itself can't be matched, so use the fallback (or the first case when
        // there's no fallback) instead
        if (typeString.equals("minecraft:select")) {
            JsonElement property = jsonObject.get("property");
            Key propertyKey = property != null && property.isJsonPrimitive() ? key(property.getAsString()) : null;
            if (propertyKey != null && !propertyKey.namespace().equals(Key.MINECRAFT_NAMESPACE)) {
                ItemModel fallback = selectFallback(jsonObject);
                if (fallback != null) {
                    cir.setReturnValue(fallback);
                }
            }
            return;
        }

        // A reference can carry tints, and creative throws for a modded tint source before
        // it looks it up, so drop any the reference can't parse rather than lose the model
        if (typeString.equals("minecraft:model")) {
            stripModdedTints(jsonObject);
            return;
        }

        // A special render is a nested model whose type creative also hardcodes, so reshape
        // a modded one the same way as a top-level modded type
        if (typeString.equals("minecraft:special")) {
            JsonElement model = jsonObject.get("model");
            if (model instanceof JsonObject modelJson && isModdedType(modelJson.get("type"))) {
                ItemModel reference = specialReference(jsonObject, modelJson);
                if (reference != null) {
                    cir.setReturnValue(reference);
                }
            }
            return;
        }

        // A condition on a modded property can't be matched, so use the inactive branch;
        // a dispatch on a modded property has no observable value, so use its fallback
        if (typeString.equals("minecraft:condition")) {
            JsonElement property = jsonObject.get("property");
            Key propertyKey = property != null && property.isJsonPrimitive() ? key(property.getAsString()) : null;
            if (propertyKey != null && !propertyKey.namespace().equals(Key.MINECRAFT_NAMESPACE)) {
                ItemModel onFalse = reshape(jsonObject.get("on_false"));
                if (onFalse != null) {
                    cir.setReturnValue(onFalse);
                }
            }
            return;
        }

        if (typeString.equals("minecraft:range_dispatch")) {
            JsonElement property = jsonObject.get("property");
            Key propertyKey = property != null && property.isJsonPrimitive() ? key(property.getAsString()) : null;
            if (propertyKey != null && !propertyKey.namespace().equals(Key.MINECRAFT_NAMESPACE)) {
                ItemModel fallback = selectFallback(jsonObject);
                if (fallback != null) {
                    cir.setReturnValue(fallback);
                }
            }
            return;
        }

        // A composite is only worth parsing if every child parses; drop the modded children
        // and keep the rest, so one unparseable overlay can't kill the whole item
        if (typeString.equals("minecraft:composite")) {
            JsonElement models = jsonObject.get("models");
            if (models instanceof JsonArray modelsArray) {
                List<ItemModel> children = new ArrayList<>();
                for (JsonElement child : modelsArray) {
                    ItemModel model = reshape(child);
                    if (model != null) {
                        children.add(model);
                    }
                }

                if (!children.isEmpty()) {
                    cir.setReturnValue(ItemModel.composite(children));
                }
            }
            return;
        }

        Key typeKey = key(typeString);
        if (typeKey == null || typeKey.namespace().equals(Key.MINECRAFT_NAMESPACE)) {
            return;
        }

        // The model the item points at is under "model" or "base" depending on the type
        ItemModel reference = reference(jsonObject);
        if (reference == null) {
            // Some modded types carry no model field at all; the type id itself then names
            // the model folder, EG "create:model/wrench" points at "create:item/wrench/item"
            reference = folderReference(typeKey);
        }
        if (reference != null) {
            cir.setReturnValue(reference);
        }
    }

    /**
     * Walks an item model JSON tree in place, replacing every node creative can't parse with a
     * static model reference. This catches modded nodes nested inside vanilla ones - a modded
     * select inside a vanilla condition, say - which the per-type branches above wouldn't reach
     * because the outer node is one creative does understand.
     *
     * @param json the item model JSON to sanitize
     */
    private static void sanitize(@NotNull JsonObject json) {
        JsonElement type = json.get("type");
        if (type == null || !type.isJsonPrimitive()) {
            return;
        }

        String typeString = type.getAsString();

        // A modded type at the top of this subtree is replaced wholesale by its reference
        Key typeKey = key(typeString);
        if (typeKey != null && !typeKey.namespace().equals(Key.MINECRAFT_NAMESPACE)) {
            ItemModel reference = reference(json);
            if (reference == null) {
                reference = folderReference(typeKey);
            }
            if (reference != null) {
                replaceWithReference(json, reference);
            }
            return;
        }

        switch (typeString) {
            case "minecraft:model" -> {
                stripModdedTints(json);
                sanitizeChildren(json, "model");
            }
            case "minecraft:select", "minecraft:range_dispatch" -> {
                JsonElement property = json.get("property");
                Key propertyKey = property != null && property.isJsonPrimitive() ? key(property.getAsString()) : null;
                if (propertyKey != null && !propertyKey.namespace().equals(Key.MINECRAFT_NAMESPACE)) {
                    // The property can't be matched, so collapse to a static model
                    ItemModel fallback = selectFallback(json);
                    if (fallback != null) {
                        replaceWithReference(json, fallback);
                    }
                    return;
                }
                sanitizeChildren(json, "fallback");
                if (typeString.equals("minecraft:select")) {
                    sanitizeCases(json);
                }
            }
            case "minecraft:condition" -> {
                JsonElement property = json.get("property");
                Key propertyKey = property != null && property.isJsonPrimitive() ? key(property.getAsString()) : null;
                if (propertyKey != null && !propertyKey.namespace().equals(Key.MINECRAFT_NAMESPACE)) {
                    // The condition can't be matched, so use the inactive branch
                    ItemModel onFalse = reshape(json.get("on_false"));
                    if (onFalse != null) {
                        replaceWithReference(json, onFalse);
                    }
                    return;
                }
                sanitizeChildren(json, "on_true", "on_false");
            }
            case "minecraft:special" -> {
                JsonElement model = json.get("model");
                if (model instanceof JsonObject modelJson && isModdedType(modelJson.get("type"))) {
                    ItemModel reference = specialReference(json, modelJson);
                    if (reference != null) {
                        replaceWithReference(json, reference);
                    }
                }
            }
            case "minecraft:composite" -> sanitizeCases(json);
            default -> {
            }
        }
    }

    /**
     * Sanitizes the "model" field of a {@code minecraft:model} reference, and any nested model
     * fields, so a modded tint or nested modded type doesn't survive into creative's parse.
     *
     * @param json the item model JSON
     * @param fields the object fields whose values are item model JSONs to sanitize
     */
    private static void sanitizeChildren(@NotNull JsonObject json, String... fields) {
        for (String field : fields) {
            if (json.get(field) instanceof JsonObject child) {
                sanitize(child);
            }
        }
    }

    /**
     * Sanitizes every "model" entry of a "cases" or "models" array.
     *
     * @param json the item model JSON
     */
    private static void sanitizeCases(@NotNull JsonObject json) {
        for (String field : new String[] { "cases", "models" }) {
            if (json.get(field) instanceof JsonArray array) {
                for (JsonElement element : array) {
                    if (element instanceof JsonObject entry) {
                        // Select cases hold their model under "model", composite models are the
                        // entry itself
                        if (entry.get("model") instanceof JsonObject model) {
                            sanitize(model);
                        } else {
                            sanitize(entry);
                        }
                    }
                }
            }
        }
    }

    /**
     * Replaces a node in its parent with a plain model reference. Since a JSON object can't
     * replace itself, this rewrites the node's own fields into a reference shape that creative
     * parses as {@code minecraft:model}.
     *
     * @param json the node to rewrite
     * @param reference the reference to rewrite it into
     */
    private static void replaceWithReference(@NotNull JsonObject json, @NotNull ItemModel reference) {
        if (reference instanceof team.unnamed.creative.item.ReferenceItemModel referenceModel) {
            // Clear every field, then write the reference shape creative parses
            json.entrySet().clear();
            json.addProperty("type", "minecraft:model");
            json.addProperty("model", referenceModel.model().toString());
        }
    }

    /**
     * Reshapes a nested item model JSON, returning null when it can't be parsed. Used for
     * composite children and condition branches, where an unparseable child is dropped
     * instead of taking the whole definition with it.
     *
     * @param json the nested item model JSON
     * @return the reshaped model, or null if it can't be parsed
     */
    @Nullable
    private static ItemModel reshape(@Nullable JsonElement json) {
        if (!(json instanceof JsonObject jsonObject)) {
            return null;
        }

        JsonElement type = jsonObject.get("type");
        if (type == null || !type.isJsonPrimitive()) {
            return null;
        }

        String typeString = type.getAsString();

        if (typeString.equals("minecraft:model")) {
            stripModdedTints(jsonObject);
            return reference(jsonObject);
        }

        if (typeString.equals("minecraft:select")) {
            JsonElement property = jsonObject.get("property");
            Key propertyKey = property != null && property.isJsonPrimitive() ? key(property.getAsString()) : null;
            if (propertyKey != null && !propertyKey.namespace().equals(Key.MINECRAFT_NAMESPACE)) {
                return selectFallback(jsonObject);
            }
            return null;
        }

        if (typeString.equals("minecraft:condition")) {
            JsonElement property = jsonObject.get("property");
            Key propertyKey = property != null && property.isJsonPrimitive() ? key(property.getAsString()) : null;
            if (propertyKey != null && !propertyKey.namespace().equals(Key.MINECRAFT_NAMESPACE)) {
                return reshape(jsonObject.get("on_false"));
            }
            return null;
        }

        if (typeString.equals("minecraft:range_dispatch")) {
            JsonElement property = jsonObject.get("property");
            Key propertyKey = property != null && property.isJsonPrimitive() ? key(property.getAsString()) : null;
            if (propertyKey != null && !propertyKey.namespace().equals(Key.MINECRAFT_NAMESPACE)) {
                return selectFallback(jsonObject);
            }
            return null;
        }

        if (typeString.equals("minecraft:special")) {
            JsonElement model = jsonObject.get("model");
            if (model instanceof JsonObject modelJson && isModdedType(modelJson.get("type"))) {
                return specialReference(jsonObject, modelJson);
            }
            return null;
        }

        if (typeString.equals("minecraft:composite")) {
            JsonElement models = jsonObject.get("models");
            if (models instanceof JsonArray modelsArray) {
                List<ItemModel> children = new ArrayList<>();
                for (JsonElement child : modelsArray) {
                    ItemModel model = reshape(child);
                    if (model != null) {
                        children.add(model);
                    }
                }
                return children.isEmpty() ? null : ItemModel.composite(children);
            }
            return null;
        }

        if (typeString.equals("minecraft:empty") || typeString.equals("minecraft:bundle/selected_item")) {
            return ItemModel.empty();
        }

        Key typeKey = key(typeString);
        if (typeKey == null || typeKey.namespace().equals(Key.MINECRAFT_NAMESPACE)) {
            return null;
        }

        ItemModel reference = reference(jsonObject);
        return reference != null ? reference : folderReference(typeKey);
    }

    /**
     * Builds a reference from a modded type id that carries no model field, on the convention
     * that the type id names a model folder whose main model is {@code item.json}, EG
     * {@code create:model/wrench} points at {@code create:item/wrench/item}. If the model
     * doesn't exist the item is skipped later, the same as any other unresolvable reference.
     *
     * @param typeKey the modded type id
     * @return the reference, or null if the type id has no path to build one from
     */
    @Nullable
    private static ItemModel folderReference(@NotNull Key typeKey) {
        String path = typeKey.value();
        int slash = path.lastIndexOf('/');
        if (slash < 0 || slash == path.length() - 1) {
            return null;
        }

        String folder = path.substring(slash + 1);
        return reference(typeKey.namespace() + ":item/" + folder + "/item");
    }

    /**
     * Removes every tint whose type is outside the minecraft namespace, in place, as
     * creative throws for one and takes the whole item definition with it.
     *
     * @param json the {@code minecraft:model} item model JSON
     */
    private static void stripModdedTints(JsonObject json) {
        JsonElement tints = json.get("tints");
        if (!(tints instanceof JsonArray tintsArray)) {
            return;
        }

        // JsonArray can't be filtered in place, so rebuild the array without the modded tints
        JsonArray kept = new JsonArray();
        for (JsonElement element : tintsArray) {
            if (element instanceof JsonObject tint && tint.get("type") instanceof JsonPrimitive primitive) {
                Key tintKey = key(primitive.getAsString());
                if (tintKey != null && !tintKey.namespace().equals(Key.MINECRAFT_NAMESPACE)) {
                    continue;
                }
            }

            kept.add(element);
        }

        json.add("tints", kept);
    }

    /**
     * Checks whether the given type field is a primitive outside the minecraft namespace,
     * which creative can't parse.
     *
     * @param type the type field of an item model JSON
     * @return true if the type is modded
     */
    private static boolean isModdedType(@Nullable JsonElement type) {
        if (type == null || !type.isJsonPrimitive()) {
            return false;
        }

        Key typeKey = key(type.getAsString());
        return typeKey != null && !typeKey.namespace().equals(Key.MINECRAFT_NAMESPACE);
    }

    /**
     * Gets the model reference an item model JSON points at, which is under "model" or
     * "base" depending on the type.
     *
     * @param json the item model JSON
     * @return the model reference, or null if it has no primitive model field
     */
    @Nullable
    private static ItemModel reference(@Nullable JsonObject json) {
        if (json == null) {
            return null;
        }

        JsonElement model = modelField(json);
        return model != null && model.isJsonPrimitive() ? reference(model.getAsString()) : null;
    }

    @Nullable
    private static ItemModel reference(@Nullable String model) {
        Key key = key(model);
        return key == null ? null : ItemModel.reference(key, List.of());
    }

    /**
     * Gets the model field of an item model JSON, which is under "model" or "base"
     * depending on the type.
     *
     * @param json the item model JSON
     * @return the model field, or null if it has neither
     */
    @Nullable
    private static JsonElement modelField(JsonObject json) {
        JsonElement model = json.get("model");
        return model == null || model.isJsonNull() ? json.get("base") : model;
    }

    /**
     * Gets a static model for a select keyed off a modded property. The fallback is used when
     * present; with no fallback the first case's model is used, since the property can't be
     * matched and any case is as good as another for a static icon.
     *
     * @param selectJson the {@code minecraft:select} item model JSON
     * @return the model, or null if there's nothing usable
     */
    @Nullable
    private static ItemModel selectFallback(JsonObject selectJson) {
        JsonElement fallback = selectJson.get("fallback");
        if (fallback instanceof JsonObject fallbackJson) {
            ItemModel reference = reference(fallbackJson);
            if (reference != null) {
                return reference;
            }
        }

        JsonElement cases = selectJson.get("cases");
        if (cases instanceof JsonArray casesArray && !casesArray.isEmpty() && casesArray.get(0) instanceof JsonObject firstCase) {
            return reshape(firstCase.get("model"));
        }

        return null;
    }

    /**
     * Gets the model reference for a {@code minecraft:special} whose nested type is modded. The
     * nested type may carry its own reference, but special render types often don't - then the
     * outer "base" is the only model the item points at. The nested "model" field holds the type
     * object, not a reference, so the outer "base" is read directly.
     *
     * @param json the special item model JSON
     * @param modelJson the nested modded type JSON
     * @return the reference, or null if there's nothing usable
     */
    @Nullable
    private static ItemModel specialReference(@NotNull JsonObject json, @NotNull JsonObject modelJson) {
        ItemModel reference = reference(modelJson);
        if (reference == null) {
            JsonElement base = json.get("base");
            if (base != null && base.isJsonPrimitive()) {
                reference = reference(base.getAsString());
            }
        }
        if (reference == null) {
            // The nested type may name a model folder, EG "create:model/wrench"
            Key typeKey = key(modelJson.get("type").getAsString());
            if (typeKey != null) {
                reference = folderReference(typeKey);
            }
        }
        return reference;
    }

    /**
     * Parses a key, returning null for an invalid one so a malformed mod ID can't abort the
     * whole deserialization pass.
     */
    @Nullable
    private static Key key(@Nullable String value) {
        if (value == null) {
            return null;
        }

        try {
            return Key.key(value);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
