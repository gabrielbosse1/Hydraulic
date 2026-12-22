package org.geysermc.hydraulic.item;

import com.google.auto.service.AutoService;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.kyori.adventure.key.Key;
import net.minecraft.core.DefaultedRegistry;
import net.minecraft.core.component.DataComponents;
import net.minecraft.locale.Language;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.*;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Block;
import org.geysermc.geyser.api.block.custom.CustomBlockData;
import org.geysermc.geyser.api.block.custom.NonVanillaCustomBlockData;
import org.geysermc.geyser.api.block.custom.component.BoxComponent;
import org.geysermc.geyser.api.block.custom.component.CustomBlockComponents;
import org.geysermc.geyser.api.block.custom.component.GeometryComponent;
import org.geysermc.geyser.api.block.custom.component.MaterialInstance;
import org.geysermc.geyser.api.event.lifecycle.GeyserDefineCustomBlocksEvent;
import org.geysermc.geyser.api.event.lifecycle.GeyserDefineCustomItemsEvent;
import org.geysermc.geyser.api.item.custom.v2.CustomItemBedrockOptions;
import org.geysermc.geyser.api.item.custom.v2.NonVanillaCustomItemDefinition;
import org.geysermc.geyser.api.item.custom.v2.component.geyser.GeyserBlockPlacer;
import org.geysermc.geyser.api.item.custom.v2.component.geyser.GeyserChargeable;
import org.geysermc.geyser.api.item.custom.v2.component.geyser.GeyserItemDataComponents;
import org.geysermc.hydraulic.pack.PackLogListener;
import org.geysermc.hydraulic.pack.PackModule;
import org.geysermc.hydraulic.pack.TexturePackModule;
import org.geysermc.hydraulic.pack.context.PackEventContext;
import org.geysermc.hydraulic.pack.context.PackPostProcessContext;
import org.geysermc.hydraulic.pack.context.PackPreProcessContext;
import org.geysermc.hydraulic.block.Materials;
import org.geysermc.hydraulic.component.ComponentConverter;
import org.geysermc.hydraulic.util.GeometryNaming;
import org.geysermc.hydraulic.util.HydraulicKey;
import org.geysermc.hydraulic.util.ImageUtil;
import org.geysermc.hydraulic.util.PackUtil;
import org.geysermc.pack.bedrock.resource.BedrockResourcePack;
import org.geysermc.pack.converter.type.model.ModelStitcher;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import team.unnamed.creative.ResourcePack;
import team.unnamed.creative.item.*;
import team.unnamed.creative.item.tint.ConstantTintSource;
import team.unnamed.creative.item.tint.GrassTintSource;
import team.unnamed.creative.model.Model;
import team.unnamed.creative.model.ModelTexture;
import team.unnamed.creative.texture.Texture;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

@AutoService(PackModule.class)
public class ItemPackModule extends TexturePackModule<ItemPackModule> {
    private final Set<Identifier> itemsWith2dIcon = new LinkedHashSet<>();
    private final Set<Identifier> handheldItems = new LinkedHashSet<>();
    private final Map<String, String> itemBuiltinTexture = new HashMap<>();
    private final Map<Identifier, Integer> itemTints = new HashMap<>();
    // Items whose model is a modded 3D type we can't parse, but whose texture works as an icon
    private final Map<Identifier, Key> fallbackIcons = new LinkedHashMap<>();
    // The model each item's definition resolved to, which isn't always the conventional
    // item/<path> model the pack build looks for, EG a select dispatching to an inventory variant
    private final Map<Identifier, Model> iconModels = new HashMap<>();
    // Items whose icon texture the pack never writes, EG one built on a vanilla texture; their
    // item_texture entry would point at a missing file, so they keep the builtin icon instead
    private final Set<Identifier> itemsWithoutIconFile = new LinkedHashSet<>();
    // Items whose model resolves to no texture at all, EG an empty creative-tab placeholder.
    // Geyser still registers them, which leaves a phantom item with no icon in the menu
    private final Set<Identifier> itemsWithoutAnyIcon = new LinkedHashSet<>();
    // Block items whose Java item model is a distinct 3D model. Bedrock's item icon uses the
    // block's geometry, so these need a custom block built from the item model to render fully.
    private final Map<Identifier, Key> blockItemModels = new LinkedHashMap<>();
    private final Map<Key, Materials.Material> blockItemMaterials = new HashMap<>();
    // Every module instance hears the block event, so keep the registrations and their Bedrock
    // identifiers in shared, read-only-after-startup state
    private static final Set<String> REGISTERED_ITEM_BLOCKS = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static final Map<Identifier, org.geysermc.geyser.api.util.Identifier> ITEM_RENDER_BLOCKS = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<String, Set<String>> sharedSegments = new HashMap<>();
    private final Map<String, ImageUtil.Transparency> textureTransparency = new HashMap<>();
    private BufferedImage grassColormap;

    public ItemPackModule() {
        this.listenOn(GeyserDefineCustomItemsEvent.class, this::onDefineCustomItems);
        this.listenOn(GeyserDefineCustomBlocksEvent.class, this::onDefineCustomBlocks);

        this.preProcess(this::preProcess);
        this.postProcess(this::postProcess);
    }

    private void handleModel(@NotNull PackPreProcessContext<ItemPackModule> context, ItemModel itemModel, Identifier itemLocation) {
        if (itemModel instanceof ReferenceItemModel referenceModel) {
            // Bedrock can't tint item icons, so the tint is baked into the texture instead
            if (!referenceModel.tints().isEmpty()) {
                switch (referenceModel.tints().getFirst()) {
                    case ConstantTintSource constantTint -> itemTints.put(itemLocation, constantTint.tint());
                    case GrassTintSource grassTint -> {
                        Integer grassColor = grassColor(context, grassTint.temperature(), grassTint.downfall());
                        if (grassColor != null) {
                            itemTints.put(itemLocation, grassColor);
                        }
                    }
                    default -> {
                    }
                }
            }

            Key modelKey = referenceModel.model();
            Model model = context.modelProvider().model(modelKey);
            if (model == null) {
                context.logger().debug("Could not resolve model {} for item {}", modelKey, itemLocation);
                return;
            }

            // The pack build looks for the icon in the conventional item/<path> model, but the
            // definition can point elsewhere, so keep the model it resolved to as a fallback
            iconModels.put(itemLocation, model);

            // Work out from the base model whether it's a 2D icon or a 3D model
            handleBlockModel(context, itemLocation, model, BuiltInRegistries.ITEM.getValue(itemLocation) instanceof BlockItem);
        } else if (itemModel instanceof SelectItemModel selectModel) { // See if we can actually do select models here
            handleModel(context, selectModel.fallback(), itemLocation);
        } else if (itemModel instanceof ConditionItemModel conditionModel) {
            handleModel(context, conditionModel.onTrue(), itemLocation);
        } else if (itemModel instanceof CompositeItemModel compositeModel) { // TODO: See if we can stitch together item models, for now this will use just the first model
            List<ItemModel> models = compositeModel.models();
            if (!models.isEmpty()) {
                handleModel(context, models.getFirst(), itemLocation);
            }
        } else if (itemModel instanceof RangeDispatchItemModel rangeDispatchModel) {
            handleModel(context, rangeDispatchModel.fallback(), itemLocation);
        }
        // A modded item model type is reshaped into a plain reference by the ItemSerializerMixin,
        // so it arrives at the ReferenceItemModel branch above
    }

    /**
     * Works out whether the given item model is a 2D icon or a 3D model, like the game does:
     * a model with elements renders as a 3D cuboid, anything else (e.g. an item/generated
     * archetype) renders as a flat icon. A block's 3D model is left alone, so the item uses the
     * block's 3D rendering as its icon, while a 2D model gets the model's texture as an icon. A
     * non-block item has no block form to fall back on, so it gets a texture icon even when its
     * model has elements. An item only ever lands in {@code itemsWith2dIcon} or
     * {@code fallbackIcons}, never both; the icon precedence in {@link #onDefineCustomItems}
     * documents how the two interact with the other icon sources.
     */
    private void handleBlockModel(@NotNull PackPreProcessContext<ItemPackModule> context, @NotNull Identifier itemLocation, @NotNull Model baseModel, boolean isBlockItem) {
        List<Key> parents = PackUtil.modelParents(context.modelProvider(), baseModel);

        if (markIf2d(itemLocation, baseModel, parents)) {
            return;
        }

        // Models from other mods or vanilla (e.g. minecraft:block/basalt) aren't covered above
        Model model = new ModelStitcher(context.modelProvider(), baseModel, new PackLogListener(context.logger())).stitch();
        if (model != null && !model.elements().isEmpty() && isBlockItem) {
            // A 3D model on a block: Bedrock would use the block's default-state geometry as the
            // icon, which is often a different model from the one Java draws for the item. Keep
            // the model so a custom block can be registered for the item render below.
            blockItemModels.put(itemLocation, baseModel.key());
            return;
        }

        // No 3D model to render, so fall back to the model's texture as an icon
        ModelTexture layer0 = PackUtil.firstTextureLayer(model);
        if (layer0 != null && layer0.key() != null) {
            fallbackIcons.put(itemLocation, layer0.key());
            context.logger().debug("Item {} has no 3D model, falling back to texture {}", itemLocation, layer0.key());
            return;
        }

        // Some models keep their texture in a named variable slot instead of layer0, with the
        // particle texture referencing it, EG a package item whose artwork is slot "2". Check
        // these before the particle texture: the particle is often a shared vanilla block
        // texture the pack can't ship, while a named slot holds the item's own artwork. Either
        // slot can be the vanilla one though (EG a wand whose variables are obsidian but whose
        // particle is its own brass), so only a texture the pack ships can back the icon
        Key variableTexture = null;
        for (Key candidate : variableTextures(context, model)) {
            if (packOwnsTexture(context, candidate)) {
                variableTexture = candidate;
                break;
            }
        }
        if (variableTexture != null) {
            fallbackIcons.put(itemLocation, variableTexture);
            context.logger().debug("Item {} has no layer0 texture, falling back to variable texture {}", itemLocation, variableTexture);
            return;
        }

        // Some models carry no layer0 texture at all, only the particle texture the game uses
        // for breaking effects. It's still the item's own artwork, so use it as the icon
        ModelTexture particle = model.textures() == null ? null : model.textures().particle();
        if (particle != null && particle.key() != null && packOwnsTexture(context, particle.key())) {
            fallbackIcons.put(itemLocation, particle.key());
            context.logger().debug("Item {} has no layer0 texture, falling back to particle texture {}", itemLocation, particle.key());
        }

        // No texture at all to back an icon. Block items can still use the block render, but a
        // plain item with an empty model would be registered as an invisible menu entry.
        if (!isBlockItem && !itemsWith2dIcon.contains(itemLocation) && !fallbackIcons.containsKey(itemLocation)) {
            itemsWithoutAnyIcon.add(itemLocation);
        }
    }

    /**
     * Whether the mod's packs ship the given texture. The pack only writes the mod's own
     * texture files, so a vanilla texture (EG {@code block/obsidian}) has no file behind it
     * and an icon pointing at it would be a missing reference the client reports.
     *
     * @param context the pack context
     * @param texture the texture key to look up, without the .png suffix
     * @return true if a pack ships the texture
     */
    private boolean packOwnsTexture(@NotNull PackPreProcessContext<ItemPackModule> context, @NotNull Key texture) {
        Key file = Key.key(texture.namespace(), texture.value() + ".png");
        for (Texture ignored : context.assets(pack -> {
            Texture found = pack.texture(file);
            return found == null ? List.of() : List.of(found);
        })) {
            return true;
        }
        return false;
    }

    /**
     * Gets the textures the model's variable slots resolve to, following slot references the
     * way Java does, or an empty list if the model has no variables or none resolve to a
     * texture. The first slot is not necessarily the item's own artwork, so callers should
     * check each one against what the pack ships.
     *
     * @param context the pack context
     * @param model the stitched model to get variable textures of
     * @return the variable textures in slot order
     */
    @NotNull
    private List<Key> variableTextures(@NotNull PackPreProcessContext<ItemPackModule> context, @NotNull Model model) {
        if (model.textures() == null || model.textures().variables().isEmpty()) {
            return List.of();
        }

        List<Key> textures = new ArrayList<>();
        for (String texture : PackUtil.resolveTextureSlots(model, context.modelProvider()).values()) {
            textures.add(Key.key(texture));
        }
        return textures;
    }

    /**
     * Marks the item as a 2D icon if its model is one of the flat vanilla archetypes, the same
     * way the game renders them: a model whose parent chain reaches {@code item/generated},
     * {@code item/handheld} or {@code builtin/generated} draws as a flat icon rather than a 3D
     * cuboid.
     *
     * @param itemLocation the item being handled
     * @param baseModel the item's base model
     * @param parents the model's parent chain, see {@link PackUtil#modelParents}
     * @return true if the item was marked as a 2D icon
     */
    private boolean markIf2d(@NotNull Identifier itemLocation, @NotNull Model baseModel, @NotNull List<Key> parents) {
        if (parents.contains(Model.ITEM_HANDHELD)) {
            itemsWith2dIcon.add(itemLocation); // item/handheld has the parent item/generated, so treat it as 2D
            handheldItems.add(itemLocation);
            return true;
        }

        if (parents.contains(Model.ITEM_GENERATED) || parents.contains(Model.BUILT_IN_GENERATED)) {
            itemsWith2dIcon.add(itemLocation);
            return true;
        }

        return false;
    }

    /**
     * Gets the grass colour for the given climate from the vanilla grass colormap, the same way Java does.
     *
     * @param context the pre-process context
     * @param temperature the temperature
     * @param downfall the downfall
     * @return the grass colour in RGB, or null if the colormap couldn't be read
     */
    @Nullable
    private Integer grassColor(@NotNull PackPreProcessContext<ItemPackModule> context, float temperature, float downfall) {
        if (grassColormap == null) {
            Texture texture = context.vanillaPack().texture(Key.key("colormap/grass.png"));
            grassColormap = texture == null ? null : ImageUtil.read(texture.data());
            if (grassColormap == null) {
                return null;
            }
        }

        temperature = Math.clamp(temperature, 0, 1);
        downfall = Math.clamp(downfall, 0, 1) * temperature;
        int x = (int) ((1 - temperature) * 255);
        int y = (int) ((1 - downfall) * 255);
        return grassColormap.getRGB(x, y) & 0xFFFFFF;
    }

    private void preProcess(@NotNull PackPreProcessContext<ItemPackModule> context) {
        // The converter uses the same shared-segment rule when it names the geometry it writes,
        // so work it out from the same set of model keys before deciding which item geometries
        // need a custom block for their icon
        Map<String, List<Key>> modelsByNamespace = new HashMap<>();
        for (Model model : context.assets(ResourcePack::models)) {
            modelsByNamespace.computeIfAbsent(model.key().namespace(), namespace -> new ArrayList<>()).add(model.key());
        }
        for (Texture texture : context.assets(ResourcePack::textures)) {
            ImageUtil.Transparency transparency = ImageUtil.transparency(texture.data());
            if (transparency != ImageUtil.Transparency.OPAQUE) {
                this.textureTransparency.put(texture.key().toString().replace(".png", ""), transparency);
            }
        }
        for (Map.Entry<String, List<Key>> entry : modelsByNamespace.entrySet()) {
            this.sharedSegments.put(entry.getKey(), GeometryNaming.sharedSegments(entry.getValue()));
        }

        for (team.unnamed.creative.item.Item item : context.assets(ResourcePack::items)) {
            Identifier itemLocation = HydraulicKey.of(item.key()).identifier();
            handleModel(context, item.model(), itemLocation);
        }

        List<Item> items = context.registryValues(BuiltInRegistries.ITEM);
        PackLogListener packLogListener = new PackLogListener(context.logger());
        for (Item item : items) {
            Identifier itemLocation = BuiltInRegistries.ITEM.getKey(item);

            Model baseModel = context.modelProvider().model(Key.key(itemLocation.getNamespace(), "item/" + itemLocation.getPath()));
            if (baseModel == null) {
                continue;
            }

            Model model = new ModelStitcher(context.modelProvider(), baseModel, packLogListener).stitch();
            if (model == null) {
                continue;
            }

            ModelTexture layer0 = PackUtil.firstTextureLayer(model);
            if (layer0 == null) {
                continue;
            }

            Key layer0Key = layer0.key();
            if (layer0Key != null && layer0Key.namespace().equals(Key.MINECRAFT_NAMESPACE)) {
                itemBuiltinTexture.put(itemLocation.toString(), PackUtil.getTextureName(layer0Key.toString()));
            }
        }
    }

    private void postProcess(@NotNull PackPostProcessContext<ItemPackModule> context) {
        ResourcePack assets = context.javaResourcePack();
        BedrockResourcePack bedrockPack = context.bedrockResourcePack();

        // Materials for the item-model geometries are built alongside the block ones, so keep
        // the ones the custom icon blocks need while the pack's storage is still available
        for (Key modelKey : blockItemModels.values()) {
            Materials.Material material = context.storage().materials().material(modelKey.toString());
            if (material != null) {
                this.blockItemMaterials.put(modelKey, material);
            }
        }

        List<Item> items = context.registryValues(BuiltInRegistries.ITEM);

        context.logger().info("Items to convert: {} in mod {}", items.size(), context.mod().id());

        PackLogListener packLogListener = new PackLogListener(context.logger());
        for (Item item : items) {
            Identifier itemLocation = BuiltInRegistries.ITEM.getKey(item);

            Model baseModel = assets.model(Key.key(itemLocation.getNamespace(), "item/" + itemLocation.getPath()));
            Model model = baseModel == null ? null : new ModelStitcher(context.modelProvider(), baseModel, packLogListener).stitch();
            ModelTexture layer0 = PackUtil.firstTextureLayer(model);

            // The definition can point at a different model than the conventional item/<path>
            // one, EG a select dispatching to an inventory variant, so fall back to the model
            // the definition resolved to when that one carries no texture
            if (layer0 == null) {
                Model resolved = iconModels.get(itemLocation);
                if (resolved != null) {
                    model = new ModelStitcher(context.modelProvider(), resolved, packLogListener).stitch();
                    layer0 = PackUtil.firstTextureLayer(model);
                }
            }

            if (layer0 == null) {
                // Don't warn if a block as they can use the block model
                if (!(item instanceof BlockItem)) {
                    if (baseModel == null) {
                        context.logger().warn("Item {} has no item model, skipping", itemLocation);
                    } else {
                        context.logger().warn("Item {} has no layer0 texture, skipping", itemLocation);
                    }
                }

                continue;
            }

            String outputLoc = getOutputFromModel(context, layer0.key()); // TODO: sort this out, layer0.key() can be null, but the method we use doesn't want that

            // Java stacks an item model's texture layers when it draws a 2D icon, so bake the
            // overlays into the base texture the same way, EG a spawn egg's creature sprite
            BufferedImage iconImage = null;
            List<ModelTexture> layers = model.textures() == null ? null : model.textures().layers();
            if (itemsWith2dIcon.contains(itemLocation) && layers != null && layers.size() > 1) {
                Texture baseTexture = assets.texture(Key.key(layer0.key().namespace(), layer0.key().value() + ".png"));
                iconImage = baseTexture == null ? null : ImageUtil.read(baseTexture.data());
                if (iconImage != null) {
                    for (int i = 1; i < layers.size(); i++) {
                        ModelTexture layer = layers.get(i);
                        if (layer == null || layer.key() == null) {
                            continue;
                        }

                        Texture overlayTexture = assets.texture(Key.key(layer.key().namespace(), layer.key().value() + ".png"));
                        BufferedImage overlayImage = overlayTexture == null ? null : ImageUtil.read(overlayTexture.data());
                        if (overlayImage != null) {
                            iconImage = ImageUtil.composite(iconImage, overlayImage);
                        }
                    }

                    byte[] compositedPng = ImageUtil.toPng(iconImage);
                    if (compositedPng != null) {
                        outputLoc = outputLoc.replace(".png", "_layers.png");
                        bedrockPack.addExtraFile(compositedPng, outputLoc);
                    }
                }
            }

            // Bake the constant tint into the texture
            Integer tint = itemTints.get(itemLocation);
            if (tint != null) {
                if (iconImage == null) {
                    Texture texture = assets.texture(Key.key(layer0.key().namespace(), layer0.key().value() + ".png"));
                    iconImage = texture == null ? null : ImageUtil.read(texture.data());
                }

                byte[] tintedPng = iconImage == null ? null : ImageUtil.toPng(ImageUtil.tint(iconImage, tint));
                if (tintedPng != null) {
                    outputLoc = outputLoc.replace(".png", "_carried.png");
                    bedrockPack.addExtraFile(tintedPng, outputLoc);
                }
            }

            // The pack only ships the mod's own textures, so an icon whose layer0 is a vanilla
            // texture has no file behind it; an entry for one would be a reference the client
            // reports as missing, so leave the item on its builtin icon instead
            if (assets.texture(Key.key(layer0.key().namespace(), layer0.key().value() + ".png")) != null) {
                bedrockPack.addItemTexture(itemLocation.toString(), outputLoc.replace(".png", ""));
            } else {
                itemsWithoutIconFile.add(itemLocation);
            }
        }

        // Items with a modded 3D model type we can't parse, so give them an icon from their texture
        for (Map.Entry<Identifier, Key> entry : fallbackIcons.entrySet()) {
            Identifier itemLocation = entry.getKey();

            String outputLoc = getOutputFromModel(context, entry.getValue());

            // Item textures live under their own atlas layout, so no other converter writes this path
            Texture texture = assets.texture(Key.key(entry.getValue().namespace(), entry.getValue().value() + ".png"));
            if (texture == null) {
                continue;
            }

            try {
                bedrockPack.addExtraFile(texture.data().toByteArray(), outputLoc);
            } catch (IOException e) {
                context.logger().warn("Failed to read texture for item {}", itemLocation, e);
                continue;
            }

            bedrockPack.addItemTexture(itemLocation.toString(), outputLoc.replace(".png", ""));
        }
    }

    @Override
    public boolean test(@NotNull PackPostProcessContext<ItemPackModule> context) {
        return !context.registryValues(BuiltInRegistries.ITEM).isEmpty();
    }

    /**
     * Gets the Bedrock render method for a texture, so a transparent part of an item model (EG a
     * backpack's tank window) stays transparent instead of drawing as an opaque white face.
     *
     * @param texture the texture location
     * @return the render method to use
     */
    @NotNull
    private String renderMethod(@NotNull String texture) {
        return switch (this.textureTransparency.getOrDefault(texture, ImageUtil.Transparency.OPAQUE)) {
            case TRANSLUCENT -> "blend";
            case CUTOUT -> "alpha_test_single_sided";
            case OPAQUE -> "opaque";
        };
    }

    /**
     * Registers a small custom block for every block item whose Java item model is a distinct
     * 3D model. Bedrock draws an item with the geometry of the block it places, so without this
     * an item whose model differs from its block (EG Create's pump or blaze burner) loses the
     * parts that exist only in the item model.
     *
     * @param context the custom block event context
     */
    private void onDefineCustomBlocks(PackEventContext<GeyserDefineCustomBlocksEvent, ItemPackModule> context) {
        GeyserDefineCustomBlocksEvent event = context.event();

        // The converter is the source of truth for geometry names: it folds shared path segments
        // and may only write a baked variant. Read what it actually wrote rather than Deriving a
        // name here, since a geometry that does not exist makes the item render as empty.
        Set<String> geometries = new HashSet<>();
        Map<String, Set<String>> geometrySlots = new HashMap<>();
        Path packPath = context.storage().pack();
        if (Files.isRegularFile(packPath)) {
            try (ZipFile zip = new ZipFile(packPath.toFile())) {
                Enumeration<? extends ZipEntry> entries = zip.entries();
                while (entries.hasMoreElements()) {
                    ZipEntry entry = entries.nextElement();
                    String entryName = entry.getName();
                    if (!entryName.startsWith("models/blocks/") || !entryName.endsWith(".json")) {
                        continue;
                    }

                    try (InputStreamReader reader = new InputStreamReader(zip.getInputStream(entry), StandardCharsets.UTF_8)) {
                        StringBuilder text = new StringBuilder();
                        char[] buffer = new char[8192];
                        int read;
                        while ((read = reader.read(buffer)) != -1) {
                            text.append(buffer, 0, read);
                        }
                        String json = text.toString();
                        JsonObject file = JsonParser.parseString(json).getAsJsonObject();
                        JsonArray models = file.getAsJsonArray("minecraft:geometry");
                        if (models == null) {
                            continue;
                        }
                        Set<String> slots = new HashSet<>();
                        java.util.regex.Matcher matcher = java.util.regex.Pattern
                                .compile("\"material_instance\"\\s*:\\s*\"([^\"]+)\"").matcher(json);
                        while (matcher.find()) {
                            slots.add(matcher.group(1));
                        }
                        for (JsonElement model : models) {
                            JsonObject description = model.getAsJsonObject().getAsJsonObject("description");
                            if (description != null && description.has("identifier")) {
                                String identifier = description.get("identifier").getAsString();
                                geometries.add(identifier);
                                geometrySlots.put(identifier, slots);
                            }
                        }
                    } catch (Exception ignored) {
                        // A file the converter wrote but this parser can't read is simply not used
                    }
                }
            } catch (IOException e) {
                context.logger().warn("Could not read geometries from {}: {}", packPath, e.getMessage());
            }
        }

        for (Map.Entry<Identifier, Key> entry : blockItemModels.entrySet()) {
            Identifier itemLocation = entry.getKey();
            Key modelKey = entry.getValue();
            String name = "hydraulic_item_" + itemLocation.getPath().replace('/', '_').replace('.', '_');
            if (!REGISTERED_ITEM_BLOCKS.add(itemLocation.getNamespace() + ":" + name)) {
                continue;
            }

            String value = modelKey.value();
            int slash = value.lastIndexOf('/');
            String segment = slash == -1 ? value : value.substring(slash + 1);
            String folder = slash == -1 ? "" : value.substring(0, slash).replace('/', '_');
            String prefix = "geometry." + modelKey.namespace() + ".";
            String geoName = null;
            for (String candidate : new String[] {
                    prefix + GeometryNaming.geometrySegment(modelKey, sharedSegments.getOrDefault(modelKey.namespace(), Set.of())),
                    prefix + folder + "_" + segment,
                    prefix + segment
            }) {
                if (geometries.contains(candidate)) {
                    geoName = candidate;
                    break;
                }
            }
            if (geoName == null) {
                // No geometry was written for this model, so leave the item on the block's icon
                REGISTERED_ITEM_BLOCKS.remove(itemLocation.getNamespace() + ":" + name);
                continue;
            }

            CustomBlockComponents.Builder components = CustomBlockComponents.builder()
                    .geometry(GeometryComponent.builder().identifier(geoName).build())
                    .collisionBox(BoxComponent.emptyBox())
                    .selectionBox(BoxComponent.emptyBox());

            Materials.Material material = this.blockItemMaterials.get(modelKey);
            Set<String> supplied = new HashSet<>();
            if (material != null && !material.textures().isEmpty()) {
                for (Map.Entry<String, String> texture : material.textures().entrySet()) {
                    String slot = texture.getKey().equals("particle") ? "*" : texture.getKey();
                    supplied.add(slot);
                    components.materialInstance(slot, MaterialInstance.builder()
                            .texture(PackUtil.getTextureName(texture.getValue()))
                            .renderMethod(renderMethod(texture.getValue()))
                            .faceDimming(true)
                            .build());
                }
            }

            // A model can name a slot the material data doesn't (EG backpacks reference "0" while
            // their material only has "*"). Bedrock renders those faces with no texture - an
            // invisible part of the model - so give every slot the geometry uses a material
            String defaultTexture = material != null && !material.textures().isEmpty()
                    ? material.textures().getOrDefault("particle", material.textures().values().iterator().next())
                    : modelKey.toString();
            Set<String> required = new HashSet<>(geometrySlots.getOrDefault(geoName, Set.of()));
            required.add("*");
            for (String slot : required) {
                if (supplied.contains(slot)) {
                    continue;
                }
                components.materialInstance(slot, MaterialInstance.builder()
                        .texture(PackUtil.getTextureName(defaultTexture))
                        .renderMethod(renderMethod(defaultTexture))
                        .faceDimming(true)
                        .build());
            }

            CustomBlockData data = NonVanillaCustomBlockData.builder()
                    .name(name)
                    .namespace(itemLocation.getNamespace())
                    .includedInCreativeInventory(false)
                    .components(components.build())
                    .build();

            try {
                event.register(data);
                event.registerItemOverride(itemLocation.toString(), data);
                ITEM_RENDER_BLOCKS.put(itemLocation, org.geysermc.geyser.api.util.Identifier.of(itemLocation.getNamespace(), name));
            } catch (IllegalArgumentException e) {
                REGISTERED_ITEM_BLOCKS.remove(itemLocation.getNamespace() + ":" + name);
                context.logger().warn("Could not register item render block for {}: {}", itemLocation, e.getMessage());
            }
        }
    }

    private void onDefineCustomItems(PackEventContext<GeyserDefineCustomItemsEvent, ItemPackModule> context) {
        GeyserDefineCustomItemsEvent event = context.event();
        List<Item> items = context.registryValues(BuiltInRegistries.ITEM);

        DefaultedRegistry<Item> registry = BuiltInRegistries.ITEM;
        for (Item item : items) {
            Identifier itemLocation = registry.getKey(item);

            // An empty placeholder model (EG alexsmobs:tab_icon) has no texture to render as an
            // icon, so registering it only adds an invisible entry to the creative menu
            if (itemsWithoutAnyIcon.contains(itemLocation)) {
                continue;
            }

            try {
                NonVanillaCustomItemDefinition.Builder customItemDefinition = NonVanillaCustomItemDefinition.builder(
                        org.geysermc.geyser.api.util.Identifier.of(itemLocation.toString()),
                        org.geysermc.geyser.api.util.Identifier.of(itemLocation.toString()),
                        registry.getId(item)
                )
                        .displayName("%" + item.getDescriptionId());

                CustomItemBedrockOptions.Builder customItemOptions = CustomItemBedrockOptions.builder()
                        .allowOffhand(true);

                // The icon is written by up to four sources, last one wins: the builtin texture,
                // the 2D icon, the fallback texture icon, then the bow/crossbow overrides below
                // Allow minecraft namespace texture to be used (remapped as hydraulic)
                if (itemBuiltinTexture.containsKey(itemLocation.toString())) {
                    customItemOptions.icon(itemBuiltinTexture.get(itemLocation.toString()));
                }

                // Without an entry in item_texture.json the item's own key resolves to nothing,
                // so an item whose texture the pack never wrote stays on the builtin icon
                boolean hasOwnIcon = !itemsWithoutIconFile.contains(itemLocation);

                // Add the icon if it should have an icon
                boolean is2d = itemsWith2dIcon.contains(itemLocation);
                if (is2d && hasOwnIcon) {
                    customItemOptions.icon(itemLocation.toString());
                }

                // Items with a modded 3D model type use the texture as an icon instead. The icon is
                // the item's own identifier, which is the key the fallback icon was registered under
                // in item_texture.json, the shorthand Bedrock resolves
                Key fallbackIcon = fallbackIcons.get(itemLocation);
                if (fallbackIcon != null) {
                    customItemOptions.icon(itemLocation.toString());
                }

                // Make it handheld if need be
                if (handheldItems.contains(itemLocation)) {
                    customItemOptions.displayHandheld(true);
                }

                // Set the creative mappings
                CreativeMappings.setup(item, customItemOptions);

                // Set all bedrock components using what java components we have
                ComponentConverter.setGeyserComponents(
                        item.components(),
                        customItemDefinition,
                        customItemOptions
                );

                // Set the needed component for bows to work correctly
                if (item instanceof BowItem) {
                    customItemDefinition.component(
                            GeyserItemDataComponents.CHARGEABLE,
                            GeyserChargeable.builder()
                                    .maxDrawDuration(1f)
                                    .chargeOnDraw(false)
                    );

                    // Include the default icon, this won't change in the hotbar when used but this works the best for now
                    if (hasOwnIcon) {
                        customItemOptions.icon(itemLocation.toString());
                    }
                }

                // Set the needed component for crossbows to work correctly
                if (item instanceof CrossbowItem) {
                    customItemDefinition.component(
                            GeyserItemDataComponents.CHARGEABLE,
                            GeyserChargeable.builder()
                                    .maxDrawDuration(0f)
                                    .chargeOnDraw(true)
                    );

                    // Include the default icon, this won't change in the hotbar when used but this works the best for now
                    if (hasOwnIcon) {
                        customItemOptions.icon(itemLocation.toString());
                    }
                }

                if (item instanceof BlockItem blockItem) {
                    // Set the block_placer component to the correct block
                    // This fixes animations sometimes not showing
                    Block block = blockItem.getBlock();

                    // A 2D icon item uses its own icon rather than the block's rendering, and so
                    // does one with a fallback texture icon, since its model has no block form
                    // A 3D item model gets its own custom block so the icon shows the Java item
                    // rather than the placed block's default state, which often omits parts
                    org.geysermc.geyser.api.util.Identifier renderBlock = ITEM_RENDER_BLOCKS.get(itemLocation);
                    customItemDefinition.component(
                            GeyserItemDataComponents.BLOCK_PLACER,
                            GeyserBlockPlacer.of(renderBlock != null ? renderBlock : HydraulicKey.of(BuiltInRegistries.BLOCK.getKey(block)), !is2d)
                    );

                    CreativeMappings.setupBlock(block, customItemOptions);
                }

                // Put the song name onto a second line of the name like Bedrock does
                JukeboxPlayable playable = item.components().get(DataComponents.JUKEBOX_PLAYABLE);
                if (playable != null && playable.song().isBound()) {
                    customItemDefinition.displayName(item.components().getOrDefault(DataComponents.RARITY, Rarity.COMMON).color()
                            + Language.getInstance().getOrDefault(item.getDescriptionId())
                            + "\n§7" + playable.song().value().description().getString() + "§f");
                }

                customItemDefinition.bedrockOptions(customItemOptions);

                event.register(customItemDefinition.build());
            } catch (Exception e) {
                context.logger().error("Unable to register {}:", itemLocation, e);
            }
        }
    }
}
