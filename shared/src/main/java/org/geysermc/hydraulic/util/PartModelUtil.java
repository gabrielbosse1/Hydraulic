package org.geysermc.hydraulic.util;

import net.kyori.adventure.key.Key;
import org.geysermc.pack.converter.type.model.ModelStitcher;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import team.unnamed.creative.base.CubeFace;
import team.unnamed.creative.model.Element;
import team.unnamed.creative.model.ElementFace;
import team.unnamed.creative.model.Model;
import team.unnamed.creative.model.ModelTexture;
import team.unnamed.creative.model.ModelTextures;

import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Rebuilds a block model a mod assembles from part models. Such a mod's variant model JSON
 * carries only a texture reference and no elements, because the mod builds the block in its own
 * code by merging part models together. Without the parts the block would render as an empty
 * model, so the elements are copied from the part models and merged into one, with every face
 * pointed at the block's own texture, exactly as the mod does when it assembles the block.
 * <p>
 * This is a heuristic for mods that store a variant's texture under
 * {@code textures/block/<folder>/<variant>} and name their part models {@code <folder>_<part>}
 * under the {@code block} folder: the parts of a variant are taken to be the part models in
 * the folder its texture lives in whose names start with that folder. Mods that lay their part
 * models out differently aren't matched and keep their empty model. The mod's model keys are
 * supplied by the caller so they can be computed once per mod.
 * <p>
 * The texture is stored as variable "0" rather than a layer, because the block's material is
 * resolved from the model's variables (see {@code BlockPackModule#getTextures}), and a layer
 * would be read as an item texture layer by the item converters, which these models aren't.
 */
public final class PartModelUtil {

    private PartModelUtil() {
    }

    /**
     * Gets the model the given block model assembles from its parts, or null if it doesn't
     * reference one. The parts are merged into one model whose texture "0" is the block's
     * texture, like the mod does when it assembles the block.
     * <p>
     * The provider is taken as a parameter because the util can't resolve models itself; both
     * callers pass the shared model provider.
     *
     * @param model the block model to reconstruct
     * @param modModelKeys the keys of every model the mod ships, see {@link BlockModelUtil#modelKeys}
     * @param provider the model provider to resolve the part models with
     * @param texture the block's texture, used as the assembled model's texture "0"
     * @param logger the logger to report unmatched models to
     * @return the assembled model, or null if the model has no parts to assemble
     */
    @Nullable
    public static Model assemble(@NotNull Model model, @NotNull Collection<Key> modModelKeys, @NotNull ModelStitcher.Provider provider, @NotNull String texture, @NotNull Logger logger) {
        // The mod names its part models after the folder its textures live in, EG the texture
        // block/backpack/standard goes with the parts block/backpack_base and block/backpack_<part>
        String prefix = partPrefix(texture);
        if (prefix == null) {
            return null;
        }

        List<Element> elements = new ArrayList<>();
        ModelTextures.Builder textures = ModelTextures.builder()
            .addVariable("0", ModelTexture.ofKey(Key.key(texture)));
        String folder = "block/" + prefix + "_";
        for (Key key : modModelKeys) {
            if (!key.namespace().equals(model.key().namespace()) || !key.value().startsWith(folder)) {
                continue;
            }

            Model partModel = provider.model(key);
            if (partModel == null) {
                continue;
            }

            // A part can carry its own texture slot, EG the backpack's front panel uses
            // "1" for the dyed-extras texture. Keep those slots instead of pointing every
            // face at the block texture, which would make the front sample the wrong art
            Map<String, String> slots = new HashMap<>();
            if (partModel.textures() != null) {
                for (Map.Entry<String, ModelTexture> variable : partModel.textures().variables().entrySet()) {
                    ModelTexture value = variable.getValue();
                    Key textureKey = value.key();
                    if (variable.getKey().equals("0") || textureKey == null
                            || textureKey.equals(Key.key("minecraft:block/dirt"))) {
                        slots.put(variable.getKey(), "0");
                        continue;
                    }

                    String slot = textureKey.value().substring(textureKey.value().lastIndexOf('/') + 1);
                    textures.addVariable(slot, value);
                    slots.put(variable.getKey(), slot);
                }
            }

            for (Element element : partModel.elements()) {
                elements.add(retarget(element, slots));
            }
        }

        if (elements.isEmpty()) {
            // The model is texture-only but no part models match the heuristic, so it stays empty
            logger.debug("No part models found for texture-only model {}", model.key());
            return null;
        }

        return Model.model()
            .key(model.key())
            // Keep the parent and ambient occlusion of the original, as the stitched model
            // carries them into the Bedrock geometry's face dimming
            .parent(model.parent())
            .ambientOcclusion(model.ambientOcclusion())
            .elements(elements)
            .textures(textures.build())
            .build();
    }

    /**
     * Gets the folder the mod's part models live in, worked out from the block's texture, EG
     * {@code block/backpack/standard} gives {@code backpack}. Returns null if the texture has
     * no such folder.
     */
    @Nullable
    private static String partPrefix(@NotNull String texture) {
        String value = texture.substring(texture.indexOf(':') + 1);
        String[] parts = value.split("/");
        // Expect block/<folder>/<variant>, so the folder is the second to last segment
        return parts.length >= 3 ? parts[parts.length - 2] : null;
    }

    /**
     * Points each face of the element at the slot its part used, mapped onto the slots the
     * assembled model defines. Dummy "0" slots become the block's texture; real extra slots
     * keep their own artwork.
     *
     * @param element the part's element
     * @param slots the part's texture variables mapped to the assembled model's slots
     * @return the element with retargeted faces
     */
    @NotNull
    private static Element retarget(@NotNull Element element, @NotNull Map<String, String> slots) {
        Map<CubeFace, ElementFace> faces = new EnumMap<>(CubeFace.class);
        for (Map.Entry<CubeFace, ElementFace> entry : element.faces().entrySet()) {
            ElementFace face = entry.getValue();
            String reference = face.texture();
            String variable = reference.startsWith("#") ? reference.substring(1) : "0";
            String slot = slots.getOrDefault(variable, "0");
            faces.put(entry.getKey(), ElementFace.face(
                face.uv(),
                "#" + slot,
                face.cullFace(),
                face.rotation(),
                face.tintIndex()
            ));
        }

        return element.toBuilder().faces(faces).build();
    }
}