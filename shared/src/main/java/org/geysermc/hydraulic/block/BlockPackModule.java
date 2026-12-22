package org.geysermc.hydraulic.block;

import com.google.auto.service.AutoService;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.kyori.adventure.key.Key;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.DefaultedRegistry;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.util.StringRepresentable;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.block.state.properties.EnumProperty;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.geysermc.geyser.api.block.custom.CustomBlockData;
import org.geysermc.geyser.api.block.custom.CustomBlockPermutation;
import org.geysermc.geyser.api.block.custom.CustomBlockState;
import org.geysermc.geyser.api.block.custom.NonVanillaCustomBlockData;
import org.geysermc.geyser.api.block.custom.component.BoxComponent;
import org.geysermc.geyser.api.block.custom.component.CustomBlockComponents;
import org.geysermc.geyser.api.block.custom.component.GeometryComponent;
import org.geysermc.geyser.api.block.custom.component.MaterialInstance;
import org.geysermc.geyser.api.block.custom.component.TransformationComponent;
import org.geysermc.geyser.api.block.custom.nonvanilla.JavaBlockState;
import org.geysermc.geyser.api.block.custom.nonvanilla.JavaBoundingBox;
import org.geysermc.geyser.api.event.lifecycle.GeyserDefineCustomBlocksEvent;
import org.geysermc.geyser.level.physics.PistonBehavior;
import org.geysermc.geyser.util.MathUtils;
import org.geysermc.hydraulic.Constants;
import org.geysermc.hydraulic.item.CreativeMappings;
import org.geysermc.hydraulic.pack.PackLogListener;
import org.geysermc.hydraulic.pack.PackModule;
import org.geysermc.hydraulic.pack.context.PackContext;
import org.geysermc.hydraulic.pack.context.PackEventContext;
import org.geysermc.hydraulic.pack.context.PackPostProcessContext;
import org.geysermc.hydraulic.pack.context.PackPreProcessContext;
import org.geysermc.hydraulic.storage.ModStorage;
import org.geysermc.hydraulic.util.BlockModelUtil;
import org.geysermc.hydraulic.util.GeoUtil;
import org.geysermc.hydraulic.util.GeometryNaming;
import org.geysermc.hydraulic.util.ImageUtil;
import org.geysermc.hydraulic.util.ObjModelUtil;
import org.geysermc.hydraulic.util.PackUtil;
import org.geysermc.hydraulic.util.PartModelUtil;
import org.geysermc.hydraulic.util.SingletonBlockGetter;
import org.geysermc.pack.bedrock.resource.BedrockResourcePack;
import org.geysermc.pack.bedrock.resource.Sounds;
import org.geysermc.pack.bedrock.resource.models.entity.ModelEntity;
import org.geysermc.pack.bedrock.resource.models.entity.modelentity.Geometry;
import org.geysermc.pack.bedrock.resource.models.entity.modelentity.geometry.Bones;
import org.geysermc.pack.bedrock.resource.models.entity.modelentity.geometry.bones.Cubes;
import org.geysermc.pack.bedrock.resource.models.entity.modelentity.geometry.bones.cubes.Uv;
import org.geysermc.pack.bedrock.resource.models.entity.modelentity.geometry.bones.cubes.uv.Down;
import org.geysermc.pack.bedrock.resource.models.entity.modelentity.geometry.bones.cubes.uv.East;
import org.geysermc.pack.bedrock.resource.models.entity.modelentity.geometry.bones.cubes.uv.North;
import org.geysermc.pack.bedrock.resource.models.entity.modelentity.geometry.bones.cubes.uv.South;
import org.geysermc.pack.bedrock.resource.models.entity.modelentity.geometry.bones.cubes.uv.Up;
import org.geysermc.pack.bedrock.resource.models.entity.modelentity.geometry.bones.cubes.uv.West;
import org.geysermc.pack.converter.type.model.ModelStitcher;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import team.unnamed.creative.ResourcePack;
import team.unnamed.creative.base.CubeFace;
import team.unnamed.creative.blockstate.Condition;
import team.unnamed.creative.blockstate.MultiVariant;
import team.unnamed.creative.blockstate.Selector;
import team.unnamed.creative.blockstate.Variant;
import team.unnamed.creative.metadata.animation.AnimationMeta;
import team.unnamed.creative.model.Element;
import team.unnamed.creative.model.ElementFace;
import team.unnamed.creative.model.Model;
import team.unnamed.creative.model.ModelTexture;
import team.unnamed.creative.model.ModelTextures;
import team.unnamed.creative.texture.Texture;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiFunction;

@AutoService(PackModule.class)
public class BlockPackModule extends PackModule<BlockPackModule> {
    private static final Gson GSON = new Gson();
    private static final String STATE_CONDITION = "query.block_property('%s') == %s";
    // TODO: Use destructible_by_mining false for unbreakable blocks once Geyser's API supports it
    private static final float UNBREAKABLE_DESTROY_TIME = 1_000_000f;
    // Bedrock drops a block geometry whose boxes leave (-0.875, -0.875, -0.875) to
    // (1.875, 1.875, 1.875) in block units, measured from the block's own corner; the output
    // geometry sits on the block's bottom centre, which puts that at -22 to 22 on x and z and
    // -14 to 30 on y. It also drops one whose boxes span more than 30 model units along an axis.
    private static final float MIN_BOUND_XZ = -22f;
    private static final float MAX_BOUND_XZ = 22f;
    private static final float MIN_BOUND_Y = -14f;
    private static final float MAX_BOUND_Y = 30f;
    private static final float MAX_SPAN = 30f;

    private final Map<String, StateDefinition> blockStates = new HashMap<>();
    private final Set<String> emptyModels = new HashSet<>();
    private final Set<String> bakedModels = new HashSet<>();
    private final Map<String, String> renderMethods = new HashMap<>();
    private final TextureVariations textureVariations = new TextureVariations();
    // Namespace -> last model path segments more than one model reuses, see GeometryNaming
    private final Map<String, Set<String>> sharedSegments = new HashMap<>();

    public BlockPackModule() {
        this.listenOn(GeyserDefineCustomBlocksEvent.class, this::onDefineCustomBlocks);

        this.preProcess(this::preProcess);
        this.postProcess(this::postProcess);
    }

    private void preProcess(@NotNull PackPreProcessContext<BlockPackModule> context) {
        // Track which block textures use transparency, used to pick the render method
        Map<String, ImageUtil.Transparency> textureTransparency = new HashMap<>();
        // Non-animated block textures this mod adds to the terrain atlas, which texture variations can point at
        Set<String> atlasTextures = new HashSet<>();
        for (Texture texture : context.assets(ResourcePack::textures)) {
            if (!texture.key().value().startsWith("block/")) {
                continue;
            }

            if (!texture.hasMetadata() || texture.meta().meta(AnimationMeta.class) == null) {
                atlasTextures.add(texture.key().toString().replace(".png", ""));
            }

            ImageUtil.Transparency transparency = ImageUtil.transparency(texture.data());
            if (transparency != ImageUtil.Transparency.OPAQUE) {
                textureTransparency.put(texture.key().toString().replace(".png", ""), transparency);
            }
        }

        for (var blockState : context.assets(ResourcePack::blockStates)) {
            this.blockStates.put(blockState.key().toString(), new StateDefinition(blockState, context.modelProvider()));
        }

        // The model JSONs can carry fields creative doesn't parse, EG a mod's texture reference,
        // so fill in the textures those point at and rebuild the models that assemble their
        // geometry from part models, before building the materials
        processModdedModels(context);

        // The converter names a geometry after a model key's last path segment, so models that
        // reuse a segment across nested folders would overwrite each other. Work out which
        // segments are shared across this mod's models, the same set the converter sees, so the
        // geometry references below resolve to the unique names the converter writes, see
        // GeometryNaming and CustomModelConverter
        Map<String, List<Key>> modelsByNamespace = new HashMap<>();
        for (Model model : context.assets(ResourcePack::models)) {
            modelsByNamespace.computeIfAbsent(model.key().namespace(), k -> new ArrayList<>()).add(model.key());
        }
        for (Map.Entry<String, List<Key>> entry : modelsByNamespace.entrySet()) {
            this.sharedSegments.put(entry.getKey(), GeometryNaming.sharedSegments(entry.getValue()));
        }

        ModStorage storage = context.storage();
        if (storage.materials().materials().isEmpty()) {
            PackLogListener packLogListener = new PackLogListener(context.logger());

            Materials materials = new Materials();
            for (Model model : context.assets(ResourcePack::models)) {
                Model stitchedModel = new ModelStitcher(context.modelProvider(), model, packLogListener).stitch();
                if (stitchedModel == null) {
                    context.logger().warn("Could not find a stitched model for block {}", model.key());
                    continue;
                }

                materials.addMaterial(model.key().toString(), createMaterial(stitchedModel));
            }

            storage.materials(materials);
        }

        // Check for empty models and pick each block's render method
        List<Block> blocks = context.registryValues(BuiltInRegistries.BLOCK);
        DefaultedRegistry<Block> registry = BuiltInRegistries.BLOCK;
        for (Block block : blocks) {
            Identifier blockLocation = registry.getKey(block);
            Map<BlockState, Model> stateModels = new HashMap<>();
            for (BlockState state : block.getStateDefinition().getPossibleStates()) {
                ModelDefinition definition = getModel(context, blockLocation, state);
                if (definition == null) {
                    continue;
                }

                Model model = definition.model();
                Key key = model.key();
                stateModels.put(state, model);

                // Models from other mods or vanilla (e.g. minecraft:block/basalt) aren't covered above
                if (storage.materials().material(key.toString()) == null) {
                    Model stitchedModel = new ModelStitcher(context.modelProvider(), model, new PackLogListener(context.logger())).stitch();
                    storage.materials().addMaterial(key.toString(), createMaterial(stitchedModel));
                }

                this.textureVariations.collect(context, state, definition, storage.materials(), atlasTextures);

                // Skip unit cube models
                if (isUnitCube(model.parent())) {
                    continue;
                }

                // Track which uvlocked variants get baked geometry (generated in CustomModelConverter)
                Variant variant = definition.variant();
                if (UvLockBaker.needsBaking(variant) && UvLockBaker.canBake(
                        new ModelStitcher(context.modelProvider(), model, new PackLogListener(context.logger())).stitch())) {
                    bakedModels.add(UvLockBaker.bakedKey(key, variant.x(), variant.y()).toString());
                }

                // Check if the model is empty
                Model stitchedModel = new ModelStitcher(context.modelProvider(), model, new PackLogListener(context.logger())).stitch();
                if (stitchedModel.elements().isEmpty()) {
                    emptyModels.add(key.toString());
                    continue;
                }
            }

            // Bedrock needs every material instance of a block to share one render method, so pick it across all states
            String renderMethod = getRenderMethod(block, stateModels, storage.materials(), textureTransparency);
            renderMethods.put(blockLocation.toString(), renderMethod);

        }

        storage.save();
    }

    /**
     * Processes the models whose JSON carries a field creative doesn't parse, EG a mod's own
     * model type that points at the texture the mod assembles the model with. Such a model has
     * no elements and no texture variables, so fill in the texture as the block's material -
     * without this the block has no material and renders with a missing texture - and rebuild
     * the model from the part models the mod assembles the block with, if it references any, so
     * the block renders as the same 3D model Java does instead of an empty model. Models that
     * load their geometry from an OBJ mesh are rebuilt from the mesh instead, see
     * {@link ObjModelUtil}.
     */
    private void processModdedModels(@NotNull PackPreProcessContext<BlockPackModule> context) {
        // Only walk the mod's model files once, to work out which of its models are part models
        Set<Key> modModelKeys = BlockModelUtil.modelKeys(context.mod(), context.logger());
        for (Model model : context.assets(ResourcePack::models)) {
            // Only models without elements can need rebuilding; a model with elements is already
            // complete, and reading the raw JSON of every model would be wasteful
            if (!model.elements().isEmpty()) {
                continue;
            }

            Key key = model.key();
            String value = key.value();
            String namespace = key.namespace();
            // The key's value is the model's path under the models folder, EG block/foo/bar, so
            // the raw JSON is read from that path rather than from its first and last segments,
            // which would drop the folders in between
            JsonObject json = BlockModelUtil.rawModel(context.mod(), context.logger(), namespace, value);
            if (json == null) {
                continue;
            }

            // A model that loads its geometry from an OBJ mesh has no elements, even though it
            // may carry texture variables, so rebuild it from the mesh, see ObjModelUtil
            if (ObjModelUtil.isObjModel(json)) {
                try {
                    Model converted = ObjModelUtil.convert(model, json, context.mod().roots(), context.modelProvider(), context.logger());
                    if (converted != null) {
                        context.logger().debug("Rebuilt {} from its OBJ mesh with {} elements", key, converted.elements().size());
                        replaceModel(context, converted);
                    }
                } catch (Exception e) {
                    // A mesh that can't be converted just keeps its empty model
                    context.logger().warn("Failed to rebuild {} from its OBJ mesh", key, e);
                }

                continue;
            }

            if (!model.textures().variables().isEmpty()) {
                continue;
            }

            // A particle-only model carries no geometry at all, only the texture the game uses
            // for breaking effects, and a blockstate can point straight at one, EG Create's
            // valve handles. The block's real model sits at the same path without the
            // particle suffix, so rebuild the empty model from that instead of leaving the
            // block invisible
            if (value.startsWith("block/") && value.endsWith("_particle") && isParticleOnly(json)) {
                String realValue = value.substring(0, value.length() - "_particle".length());
                Model real = context.modelProvider().model(Key.key(namespace, realValue));
                if (real != null) {
                    // The real model can inherit its elements from a parent, so stitch it to
                    // get the geometry it actually draws
                    Model stitched = new ModelStitcher(context.modelProvider(), real, new PackLogListener(context.logger())).stitch();
                    if (stitched != null && !stitched.elements().isEmpty()) {
                        context.logger().debug("Rebuilding particle-only model {} from {}", key, real.key());
                        replaceModel(context, stitched.toBuilder().key(key).build());
                        continue;
                    }
                }
            }

            String texture = BlockModelUtil.textureField(context.mod(), json);
            if (texture == null) {
                continue;
            }

            context.logger().debug("Filling in texture {} for block model {}", texture, key);

            Model assembled = PartModelUtil.assemble(model, modModelKeys, context.modelProvider(), texture, context.logger());
            if (assembled != null) {
                // The assembled model keeps the part's own texture slots, so build the material
                // from it; a single "*" would point a part's artwork at the wrong texture
                context.storage().materials().addMaterial(key.toString(), createMaterial(assembled));
            } else {
                context.storage().materials().addMaterial(key.toString(), new Materials.Material(
                    Map.of("*", texture),
                    Set.of()
                ));
            }
            if (assembled != null) {
                context.logger().debug("Rebuilt {} from part models", key);
                replaceModel(context, assembled);
            }
        }
    }

    /**
     * Replaces a model in the mod's pack with a rebuilt one, so the shared model provider - which
     * reads from these same packs - resolves the rebuilt model. The model converters resolve
     * their base models through the provider too, so they write the rebuilt geometry instead of
     * dropping the element-less model.
     */
    private static void replaceModel(@NotNull PackPreProcessContext<BlockPackModule> context, @NotNull Model model) {
        for (ResourcePack pack : context.packs()) {
            pack.model(model);
        }
    }

    /**
     * Checks whether a model JSON is particle-only: it carries nothing but a texture reference,
     * with no elements and no parent, so it draws no geometry at all. These exist so a mod can
     * point a blockstate at the texture the game uses for breaking effects without drawing a
     * block, EG Create's valve handles.
     *
     * @param json the model's raw JSON
     * @return true if the model has no geometry and no parent
     */
    private static boolean isParticleOnly(@NotNull JsonObject json) {
        return !json.has("elements") && !json.has("parent");
    }

    /**
     * Creates the material (resolved textures and tints) for a stitched model.
     */
    @NotNull
    static Materials.Material createMaterial(@NotNull Model stitchedModel) {
        Map<String, String> textures = new HashMap<>();
        Map<String, ModelTexture> modelTextures = getTextures(stitchedModel.textures());
        for (Map.Entry<String, ModelTexture> entry : modelTextures.entrySet()) {
            ModelTexture modelTexture = getModelTexture(modelTextures, entry.getKey());
            if (modelTexture == null || modelTexture.key() == null) {
                // LOGGER.warn("Could not find a texture for key {} in model {}", entry.getKey(), model.key());
                continue;
            }

            textures.put(entry.getKey(), modelTexture.key().toString());
        }

        Set<String> tinted = new HashSet<>();
        for (Element element : stitchedModel.elements()) {
            for (ElementFace face : element.faces().values()) {
                if (face.tintIndex() == ElementFace.DEFAULT_TINT_INDEX) {
                    continue;
                }

                // Remove the # from the texture name if it exists
                String texture = face.texture();
                texture = texture.startsWith("#") ? texture.substring(1) : texture;

                markTinted(modelTextures, texture, tinted);
            }
        }

        return new Materials.Material(textures, tinted);
    }

    private void postProcess(@NotNull PackPostProcessContext<BlockPackModule> context) {
        ResourcePack assets = context.javaResourcePack();
        BedrockResourcePack bedrockPack = context.bedrockResourcePack();

        BlockSounds sounds = BlockSounds.of(context.registryValues(BuiltInRegistries.BLOCK));
        sounds.blocks().forEach(bedrockPack::addBlock);
        Sounds blockSounds = sounds.sounds();
        if (blockSounds != null && bedrockPack.sounds() != null) {
            bedrockPack.sounds().blockSounds(blockSounds.blockSounds());
            bedrockPack.sounds().interactiveSounds(blockSounds.interactiveSounds());
        } else if (blockSounds != null) {
            bedrockPack.sounds(blockSounds);
        }

        // Runs first so the display transform patches below re-serialise the fitted geometry
        fitGeometries(bedrockPack);
        fixDegenerateUvs(bedrockPack);

        for (Texture texture : assets.textures()) {
            Key key = texture.key();
            String value = key.value();

            if (value.startsWith("block/")) {
                String outputLoc = PackUtil.blockTextureLocation(context.mod().id(), key);
                String id = PackUtil.blockTextureId(key);
                bedrockPack.addBlockTexture(id, outputLoc);

                // If the texture is animated, add it to the flipbook textures
                if (texture.hasMetadata()) {
                    AnimationMeta animationMeta = texture.meta().meta(AnimationMeta.class);
                    if (animationMeta != null) {
                        bedrockPack.addFlipbookTexture(id, outputLoc, animationMeta.frameTime());
                    }
                }
            }
        }

        addDisplayTransforms(context);
        fixBackpackOrientation(context);

        // Blocks with weighted variants that only differ in textures pick one per position
        this.textureVariations.addTo(context.mod().id(), bedrockPack);
    }

    /**
     * Brings every block geometry into the space Bedrock draws block models in. Java accepts
     * elements from -16 to 32 on each axis, but Bedrock drops a geometry whose boxes leave
     * (-0.875, -0.875, -0.875) to (1.875, 1.875, 1.875) in block units - measured from the
     * block's own corner, which puts the output geometry's bottom centre at -22 to 22 on x and
     * z and -14 to 30 on y - or whose boxes span more than 30 model units along an axis, and a
     * dropped geometry takes every block that uses it down with it, see issue #11. Models that
     * ship their element bounds the wrong way round also reach the converter as cubes with a
     * negative size, which Bedrock has no defined behaviour for, so those are flipped back to
     * the box they already describe.
     *
     * @param bedrockPack the pack whose block geometries should be fitted
     */
    private void fitGeometries(@NotNull BedrockResourcePack bedrockPack) {
        for (ModelEntity entity : bedrockPack.blockModels().values()) {
            if (entity.geometry() == null) {
                continue;
            }

            for (Geometry geometry : entity.geometry()) {
                fitGeometry(geometry);
            }
        }
    }

    /**
     * Gives faces whose UV rectangle has collapsed to zero width or height a small area. Java can
     * draw a face from a zero-area UV by sampling one texel, but Bedrock drops it, which leaves a
     * hole in models that use such faces - EG the front panel of a Traveller's Backpack.
     *
     * @param bedrockPack the pack whose block geometries should be fixed
     */
    private static void fixDegenerateUvs(@NotNull BedrockResourcePack bedrockPack) {
        for (ModelEntity entity : bedrockPack.blockModels().values()) {
            if (entity.geometry() == null) {
                continue;
            }

            for (Geometry geometry : entity.geometry()) {
                if (geometry.bones() == null) {
                    continue;
                }
                for (Bones bone : geometry.bones()) {
                    if (bone.cubes() == null) {
                        continue;
                    }
                    for (Cubes cube : bone.cubes()) {
                        Uv uv = cube.uv();
                        if (uv == null) {
                            continue;
                        }
                        fixFace(uv.north());
                        fixFace(uv.south());
                        fixFace(uv.east());
                        fixFace(uv.west());
                        fixFace(uv.up());
                        fixFace(uv.down());
                    }
                }
            }
        }
    }

    private static void fixFace(@Nullable North face) {
        if (face != null) {
            face.uvSize(fixSize(face.uvSize()));
        }
    }

    private static void fixFace(@Nullable South face) {
        if (face != null) {
            face.uvSize(fixSize(face.uvSize()));
        }
    }

    private static void fixFace(@Nullable East face) {
        if (face != null) {
            face.uvSize(fixSize(face.uvSize()));
        }
    }

    private static void fixFace(@Nullable West face) {
        if (face != null) {
            face.uvSize(fixSize(face.uvSize()));
        }
    }

    private static void fixFace(@Nullable Up face) {
        if (face != null) {
            face.uvSize(fixSize(face.uvSize()));
        }
    }

    private static void fixFace(@Nullable Down face) {
        if (face != null) {
            face.uvSize(fixSize(face.uvSize()));
        }
    }

    @Nullable
    private static float[] fixSize(@Nullable float[] size) {
        if (size == null || size.length < 2 || (size[0] != 0f && size[1] != 0f)) {
            return size;
        }
        float[] fixed = size.clone();
        if (fixed[0] == 0f) {
            fixed[0] = 0.5f;
        }
        if (fixed[1] == 0f) {
            fixed[1] = 0.5f;
        }
        return fixed;
    }

    /**
     * Fits a single geometry: flips negative box sizes the right way round, scales the whole
     * thing down if it spans more than {@link #MAX_SPAN} model units, then nudges it back
     * inside the render bounds. The scale is uniform and every pivot moves with it, so cube
     * and bone rotations keep pointing the same way.
     *
     * @param geometry the geometry to fit
     */
    private static void fitGeometry(@NotNull Geometry geometry) {
        List<Bones> bones = geometry.bones();
        if (bones == null || bones.isEmpty()) {
            return;
        }

        // An element whose from sits past its to converts to a cube with a negative size; the
        // box it describes is the same either way round, so flip it back before measuring
        for (Bones bone : bones) {
            if (bone.cubes() == null) {
                continue;
            }

            for (Cubes cube : bone.cubes()) {
                float[] origin = cube.origin();
                float[] size = cube.size();
                if (origin == null || size == null || origin.length < 3 || size.length < 3) {
                    continue;
                }

                boolean flipped = false;
                for (int axis = 0; axis < 3; axis++) {
                    if (size[axis] < 0) {
                        origin[axis] += size[axis];
                        size[axis] = -size[axis];
                        flipped = true;
                    }
                }

                if (flipped) {
                    cube.origin(origin);
                    cube.size(size);
                }
            }
        }

        float[] bounds = measure(bones);
        if (bounds == null) {
            return;
        }

        float scale = 1f;
        for (int axis = 0; axis < 3; axis++) {
            float span = bounds[axis + 3] - bounds[axis];
            if (span > MAX_SPAN) {
                scale = Math.min(scale, MAX_SPAN / span);
            }
        }

        if (scale < 1f) {
            // Keep the horizontal centre and the lowest point where they are: blocks line up
            // with their neighbours sideways and sit on the ground underneath
            float anchorX = (bounds[0] + bounds[3]) / 2f;
            float anchorY = bounds[1];
            float anchorZ = (bounds[2] + bounds[5]) / 2f;
            transform(bones, scale, 0f, 0f, 0f, anchorX, anchorY, anchorZ);

            bounds = measure(bones);
            if (bounds == null) {
                return;
            }
        }

        float dx = fitDelta(bounds[0], bounds[3], MIN_BOUND_XZ, MAX_BOUND_XZ);
        float dy = fitDelta(bounds[1], bounds[4], MIN_BOUND_Y, MAX_BOUND_Y);
        float dz = fitDelta(bounds[2], bounds[5], MIN_BOUND_XZ, MAX_BOUND_XZ);
        if (dx != 0 || dy != 0 || dz != 0) {
            transform(bones, 1f, dx, dy, dz, 0f, 0f, 0f);
        }
    }

    /**
     * Measures the axis aligned box every cube of a geometry fills.
     *
     * @param bones the geometry's bones
     * @return min x, min y, min z, max x, max y, max z, or null if there is nothing to draw
     */
    @Nullable
    private static float[] measure(@NotNull List<Bones> bones) {
        float minX = Float.POSITIVE_INFINITY;
        float minY = Float.POSITIVE_INFINITY;
        float minZ = Float.POSITIVE_INFINITY;
        float maxX = Float.NEGATIVE_INFINITY;
        float maxY = Float.NEGATIVE_INFINITY;
        float maxZ = Float.NEGATIVE_INFINITY;
        boolean hasBoxes = false;

        for (Bones bone : bones) {
            if (bone.cubes() == null) {
                continue;
            }

            for (Cubes cube : bone.cubes()) {
                float[] origin = cube.origin();
                float[] size = cube.size();
                if (origin == null || size == null || origin.length < 3 || size.length < 3) {
                    continue;
                }

                hasBoxes = true;
                minX = Math.min(minX, origin[0]);
                minY = Math.min(minY, origin[1]);
                minZ = Math.min(minZ, origin[2]);
                maxX = Math.max(maxX, origin[0] + size[0]);
                maxY = Math.max(maxY, origin[1] + size[1]);
                maxZ = Math.max(maxZ, origin[2] + size[2]);
            }
        }

        return hasBoxes ? new float[] { minX, minY, minZ, maxX, maxY, maxZ } : null;
    }

    /**
     * Moves and scales every point a geometry rotates around, plus every box it draws. The
     * scale stays uniform because that is what keeps a rotated cube's corners on the same
     * arc; a per axis scale would shear them.
     *
     * @param bones the geometry's bones
     * @param scale the scale to apply
     * @param dx the x movement to apply after scaling
     * @param dy the y movement to apply after scaling
     * @param dz the z movement to apply after scaling
     * @param anchorX the x point the scale happens around
     * @param anchorY the y point the scale happens around
     * @param anchorZ the z point the scale happens around
     */
    private static void transform(@NotNull List<Bones> bones, float scale,
                                  float dx, float dy, float dz,
                                  float anchorX, float anchorY, float anchorZ) {
        for (Bones bone : bones) {
            float[] pivot = bone.pivot();
            if (pivot != null && pivot.length >= 3) {
                bone.pivot(transform(pivot, scale, dx, dy, dz, anchorX, anchorY, anchorZ));
            }

            if (bone.cubes() == null) {
                continue;
            }

            for (Cubes cube : bone.cubes()) {
                float[] origin = cube.origin();
                if (origin != null && origin.length >= 3) {
                    cube.origin(transform(origin, scale, dx, dy, dz, anchorX, anchorY, anchorZ));
                }

                float[] cubePivot = cube.pivot();
                if (cubePivot != null && cubePivot.length >= 3) {
                    cube.pivot(transform(cubePivot, scale, dx, dy, dz, anchorX, anchorY, anchorZ));
                }

                float[] size = cube.size();
                if (size != null && size.length >= 3) {
                    cube.size(new float[] { size[0] * scale, size[1] * scale, size[2] * scale });
                }

                Float inflate = cube.inflate();
                if (inflate != null) {
                    cube.inflate(inflate * scale);
                }
            }
        }
    }

    private static float[] transform(@NotNull float[] point, float scale,
                                     float dx, float dy, float dz,
                                     float anchorX, float anchorY, float anchorZ) {
        return new float[] {
            anchorX + (point[0] - anchorX) * scale + dx,
            anchorY + (point[1] - anchorY) * scale + dy,
            anchorZ + (point[2] - anchorZ) * scale + dz
        };
    }

    private static float fitDelta(float min, float max, float boundMin, float boundMax) {
        // After the scale the span is never wider than the bounds, so at most one side is out
        if (min < boundMin) {
            return boundMin - min;
        }
        if (max > boundMax) {
            return boundMax - max;
        }
        return 0;
    }

    /**
     * Writes Java model display transforms into each block geometry, so the item form of a block
     * matches the orientation Java uses in the inventory and in hand. Bedrock 1.21.30 changed the
     * default gui {@code item_display_transforms} rotation from {@code [30, 225, 0]} to
     * {@code [30, 45, 0]}, so a geometry that doesn't set the field itself renders facing the
     * wrong way. The pack library's geometry schema has no usable field for this, so the geometry
     * model the converter already built is patched with the transform as extra JSON; the pack
     * writes extra files after the geometries, so the patched file wins.
     */
    private void addDisplayTransforms(@NotNull PackPostProcessContext<BlockPackModule> context) {
        BedrockResourcePack bedrockPack = context.bedrockResourcePack();
        Map<String, ModelEntity> blockModels = bedrockPack.blockModels();

        // The mod's own block models, whether or not a blockstate points at them; dynamic
        // renderers use models no blockstate references, and those still need their display
        Set<Key> modelKeys = new HashSet<>();
        for (Model model : context.javaResourcePack().models()) {
            modelKeys.add(model.key());
        }

        for (Key key : modelKeys) {
            Model model = context.modelProvider().model(key);
            if (model == null) {
                continue;
            }

            // A model with no elements renders as Bedrock's full block geometry, which has no
            // place for a transform, so it gets no transform here
            Model stitched = new ModelStitcher(context.modelProvider(), model, new PackLogListener(context.logger())).stitch();
            if (stitched == null || stitched.elements().isEmpty()) {
                continue;
            }

            String geometryPath = GeometryNaming.geometryPath(key, sharedSegments.getOrDefault(key.namespace(), Set.of()));
            if (geometryPath == null) {
                continue;
            }

            // Uvlocked variants use geometry with the rotation already baked in, so a display
            // transform on top would rotate them twice, see UvLockBaker
            if (hasBakedVariant(key)) {
                continue;
            }

            // The converter keys its geometry models by the file path, see ModelConverter
            ModelEntity entity = blockModels.get(geometryPath);
            if (entity == null) {
                continue;
            }

            // The model only carries its own display, so stitch it to inherit the display from
            // its parents, the way Java resolves an item's display
            JsonObject transforms = ItemDisplayTransforms.create(stitched);
            if (transforms == null) {
                continue;
            }

            // Don't clobber a transform a mod already wrote into its own geometry
            boolean hasTransforms = false;
            if (entity.geometry() != null) {
                for (Geometry geometry : entity.geometry()) {
                    if (geometry.itemDisplayTransforms() != null) {
                        hasTransforms = true;
                        break;
                    }
                }
            }

            if (hasTransforms) {
                continue;
            }

            byte[] patched = patchGeometry(entity, transforms);
            if (patched != null) {
                bedrockPack.addExtraFile(patched, geometryPath);
            }
        }
    }

    /**
     * Checks whether a block model has a uvlock-baked variant, whose geometry carries a rotation
     * baked into the model itself.
     *
     * @param key the block model key
     * @return whether the model has a baked variant
     */
    private boolean hasBakedVariant(@NotNull Key key) {
        for (String bakedKey : this.bakedModels) {
            if (bakedKey.startsWith(key.value() + "_uvlock_")) {
                return true;
            }
        }

        return false;
    }

    /**
     * Turns the backpack geometries a half turn around Y. The backpack is a dynamic model with
     * no blockstate, so {@link #addDisplayTransforms} never reaches it and the geometry renders
     * with the client's default gui rotation. Bedrock 1.21.30 changed that default from
     * {@code [30, 225, 0]} to {@code [30, 45, 0]}, which leaves the backpack facing the wrong
     * way in the inventory, so the gui rotation gets the half turn back.
     */
    private void fixBackpackOrientation(@NotNull PackPostProcessContext<BlockPackModule> context) {
        BedrockResourcePack bedrockPack = context.bedrockResourcePack();
        Map<String, ModelEntity> blockModels = bedrockPack.blockModels();

        for (Map.Entry<String, ModelEntity> entry : blockModels.entrySet()) {
            String geometryPath = entry.getKey();
            if (!geometryPath.startsWith("models/blocks/backpack")) {
                continue;
            }

            ModelEntity entity = entry.getValue();
            byte[] patched = patchGeometry(entity, backpackTransforms());
            if (patched != null) {
                bedrockPack.addExtraFile(patched, geometryPath);
            }
        }
    }

    /**
     * Builds the gui transform Bedrock would apply by default, with the half turn 1.21.30 added
     * on top removed again, so the backpack faces the same way it does in Java.
     *
     * @return the item display transforms
     */
    @NotNull
    private static JsonObject backpackTransforms() {
        JsonObject transforms = new JsonObject();
        JsonObject gui = new JsonObject();
        gui.add("translation", vector(0, 0, 0));
        gui.add("rotation", vector(30, 225, 0));
        gui.add("scale", vector(0.625f, 0.625f, 0.625f));
        transforms.add("gui", gui);
        return transforms;
    }

    private static JsonArray vector(float x, float y, float z) {
        JsonArray array = new JsonArray();
        array.add(x);
        array.add(y);
        array.add(z);
        return array;
    }

    /**
     * Builds the geometry JSON with the item display transforms added.
     *
     * @param entity the geometry the converter built for the block model
     * @param transforms the item display transforms to add
     * @return the patched JSON, or null if the geometry could not be built
     */
    @Nullable
    private static byte[] patchGeometry(@NotNull ModelEntity entity, @NotNull JsonObject transforms) {
        try {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            try (Writer writer = new OutputStreamWriter(buffer, StandardCharsets.UTF_8)) {
                GSON.toJson(entity, writer);
            }

            JsonObject geometryFile = JsonParser.parseString(buffer.toString(StandardCharsets.UTF_8)).getAsJsonObject();
            // The transforms are a property of each geometry, not of the file; a stray root key
            // makes Bedrock reject the whole file
            JsonArray geometries = geometryFile.getAsJsonArray("minecraft:geometry");
            if (geometries == null || geometries.isEmpty()) {
                return null;
            }

            for (JsonElement element : geometries) {
                if (!element.isJsonObject()) {
                    continue;
                }

                JsonObject geometry = element.getAsJsonObject();
                if (geometry.get("item_display_transforms") == null) {
                    geometry.add("item_display_transforms", transforms);
                }

                stripEmptyBoneContainers(geometry);
            }

            return GSON.toJson(geometryFile).getBytes(StandardCharsets.UTF_8);
        } catch (Exception e) {
            // A geometry that fails to patch just keeps the default orientation
            return null;
        }
    }

    /**
     * Drops the empty {@code texture_meshes} and {@code locators} containers the library's
     * serializer adds to every bone. The converter's own geometry files never carry these
     * keys, and Bedrock's schema rejects a file whose bones hold an empty texture_meshes
     * array - the client then drops the whole geometry, which leaves every block that uses
     * it invisible. An empty container carries no data, so removing it restores the shape
     * the files have when the patch step never touches them.
     *
     * @param geometry the geometry entry to clean
     */
    private static void stripEmptyBoneContainers(@NotNull JsonObject geometry) {
        JsonArray bones = geometry.getAsJsonArray("bones");
        if (bones == null) {
            return;
        }

        for (JsonElement element : bones) {
            if (!element.isJsonObject()) {
                continue;
            }

            JsonObject bone = element.getAsJsonObject();
            JsonElement textureMeshes = bone.get("texture_meshes");
            if (textureMeshes != null && textureMeshes.isJsonArray() && textureMeshes.getAsJsonArray().isEmpty()) {
                bone.remove("texture_meshes");
            }

            JsonElement locators = bone.get("locators");
            if (locators != null && locators.isJsonObject() && locators.getAsJsonObject().isEmpty()) {
                bone.remove("locators");
            }
        }
    }

    @Override
    public boolean test(@NotNull PackPostProcessContext<BlockPackModule> context) {
        return !context.registryValues(BuiltInRegistries.BLOCK).isEmpty();
    }

    private void onDefineCustomBlocks(PackEventContext<GeyserDefineCustomBlocksEvent, BlockPackModule> context) {
        GeyserDefineCustomBlocksEvent event = context.event();
        List<Block> blocks = context.registryValues(BuiltInRegistries.BLOCK);

        DefaultedRegistry<Block> registry = BuiltInRegistries.BLOCK;
        for (Block block : blocks) {
            Identifier blockLocation = registry.getKey(block);
            CustomBlockData.Builder builder = NonVanillaCustomBlockData.builder()
                    .name(blockLocation.getPath())
                    .namespace(blockLocation.getNamespace())
                    .includedInCreativeInventory(true);

            CreativeMappings.setupBlock(block, builder);

            // Bedrock uses the first value of each property as the default state (which is
            // also what the item icon renders), so put the Java default value first
            BlockState defaultState = block.defaultBlockState();
            for (Property<?> property : block.getStateDefinition().getProperties()) {
                if (property instanceof IntegerProperty intProperty) {
                    builder.intProperty(property.getName(), defaultFirst(intProperty, defaultState));
                } else if (property instanceof BooleanProperty) {
                    builder.booleanProperty(property.getName());
                } else if (property instanceof EnumProperty<?> enumProperty) {
                    builder.stringProperty(enumProperty.getName(), defaultFirst(enumProperty, defaultState).stream()
                            .map(StringRepresentable::getSerializedName)
                            .toList());
                } else {
                    // The property's values can't be mapped to a Bedrock property type, but its
                    // serialized name still matches blockstates, so register it as a string with
                    // only the default value known - the block won't vary per state, but it will
                    // at least render
                    context.logger().warn("Unknown property type {} on block {}, treating as string property",
                            property.getClass().getName(), blockLocation);
                    builder.stringProperty(property.getName(), List.of(stateValue(property, defaultState)));
                }
            }

            String renderMethod = renderMethods.getOrDefault(blockLocation.toString(), "opaque");
            boolean fluid = block instanceof LiquidBlock;

            // Calculate the base selection and collision boxes for the block
            BoxComponent baseSelectionBox = createBoxComponent(defaultState.getShape(new SingletonBlockGetter(defaultState), BlockPos.ZERO), 0, 0, true);
            BoxComponent baseCollisionBox = createBoxComponent(defaultState.getCollisionShape(new SingletonBlockGetter(defaultState), BlockPos.ZERO), 0, 0, false);

            List<CustomBlockPermutation> permutations = new ArrayList<>();
            CustomBlockComponents.Builder baseComponentBuilder = CustomBlockComponents.builder();
            for (BlockState state : block.getStateDefinition().getPossibleStates()) {
                ModelDefinition definition = getModel(context, blockLocation, state);
                if (definition == null) {
                    continue;
                }

                Model model = definition.model();
                Key key = model.key();

                // Uvlocked variants use geometry with the rotation already baked in, as rotating
                // with the transformation would also rotate the textures. See UvLockBaker
                Variant variant = definition.variant();
                Key bakedKey = UvLockBaker.bakedKey(key, variant.x(), variant.y());
                boolean baked = !isUnitCube(model.parent()) && bakedModels.contains(bakedKey.toString());
                Key geometryKey = baked ? bakedKey : key;
                // Bedrock rejects transforming the empty geometry (it has no bounds), and rotating it does nothing anyway
                boolean empty = emptyModels.contains(key.toString());
                int rotX = baked || empty ? 0 : variant.x();
                int rotY = baked || empty ? 0 : variant.y();

                CustomBlockComponents.Builder componentsBuilder = CustomBlockComponents.builder();
                if (!empty) {
                    componentsBuilder.transformation(new TransformationComponent(
                        (360 - rotX) % 360, // Rotation X
                        (360 - rotY) % 360, // Rotation Y
                        0, // Rotation Z
                        1, // Scale X
                        1, // Scale Y
                        1, // Scale Z
                        0, // Translation X
                        0, // Translation Y
                        0 // Translation Z
                    ));
                }

                if (fluid) {
                    // Fluids have no block model, so use the shared geometry for the fluid height
                    componentsBuilder.geometry(GeometryComponent.builder()
                            .identifier(GeoUtil.fluidGeometry(state.getValue(LiquidBlock.LEVEL)))
                            .build());
                } else if (!isUnitCube(model.parent())) {
                    String namespace = geometryKey.namespace();

                    // The converter may have given a model whose last segment is shared with
                    // another a folder-prefixed geometry name, so resolve the same unique name
                    // here, see GeometryNaming. Baked keys carry a rotation suffix that is never
                    // shared, so they keep their plain segment
                    String geoName;
                    if (namespace.equals(Key.MINECRAFT_NAMESPACE)) {
                        // A mod blockstate can point straight at a vanilla model (EG create:lectern_controller
                        // uses minecraft:block/lectern), but the converter only writes geometries for the
                        // mod's own models. Referencing geometry.lectern then leaves Bedrock with a dangling
                        // handle and the block renders as empty, so use the shared cube instead.
                        geoName = GeoUtil.CUBE_GEOMETRY;
                    } else {
                        String geoKey = GeometryNaming.geometrySegment(geometryKey, sharedSegments.getOrDefault(namespace, Set.of()));
                        geoName = "geometry." + namespace + "." + geoKey;
                    }

                    if (empty) {
                        // Dont warn for particle-only models as they are intentionally empty
                        if (model.parent() != null && !model.parent().asString().equals("minecraft:block/block")) {
                            context.logger().warn("Missing block model for block {}", blockLocation);
                        }
                        geoName = GeoUtil.EMPTY_GEOMETRY;
                    }

                    componentsBuilder.geometry(GeometryComponent.builder()
                            .identifier(geoName)
                            .build());
                } else if (Arrays.stream(Direction.values()).allMatch(direction -> state.skipRendering(state, direction))) {
                    // Java hides every face against the same block (e.g. glass), which needs a culling rule full_block ignores
                    componentsBuilder.geometry(GeometryComponent.builder()
                            .identifier(GeoUtil.CUBE_GEOMETRY)
                            .build());
                } else {
                    componentsBuilder.geometry(GeometryComponent.builder()
                            .identifier("minecraft:geometry.full_block")
                            .build());
                }

                // Override the base boxes if this state differs
                BoxComponent selectionBox = createBoxComponent(state.getShape(new SingletonBlockGetter(state), BlockPos.ZERO), rotX, rotY, true);
                BoxComponent collisionBox = createBoxComponent(state.getCollisionShape(new SingletonBlockGetter(state), BlockPos.ZERO), rotX, rotY, false);
                if (!selectionBox.equals(baseSelectionBox)) {
                    componentsBuilder.selectionBox(selectionBox);
                }
                if (!collisionBox.equals(baseCollisionBox)) {
                    componentsBuilder.collisionBoxes(collisionBox);
                }

                // Override light emission if this state differs
                if (state.getLightEmission() != defaultState.getLightEmission()) {
                    componentsBuilder.lightEmission(state.getLightEmission());
                }

                // Tint colours are registered client side, so guess based on the block type
                String tintMethod = block instanceof LeavesBlock ? "default_foliage" : "grass";

                Materials materials = context.storage().materials();
                Materials.Material material = materials.material(key.toString());

                if (fluid && material != null && !material.textures().isEmpty()) {
                    addFluidMaterials(componentsBuilder, material, renderMethod, model);
                } else if (material != null && !material.textures().isEmpty()) {
                    // Add a default texture, can be replaced by the below (I think)
                    Map.Entry<String, String> firstEntry = material.textures().entrySet().iterator().next();

                    componentsBuilder.materialInstance("*", createMaterialInstance(state, firstEntry.getKey(), firstEntry.getValue(), renderMethod, model, material.tinted(firstEntry.getKey()) ? tintMethod : null));

                    Map<String, String> faceMapping = getFaceMapping(model.parent());
                    if (!faceMapping.isEmpty()) {
                        for (Map.Entry<String, String> face : faceMapping.entrySet()) {
                            if (!material.textures().containsKey(face.getValue())) continue;

                            componentsBuilder.materialInstance(face.getKey(), createMaterialInstance(state, face.getValue(), material.textures().get(face.getValue()), renderMethod, model, material.tinted(face.getValue()) ? tintMethod : null));
                        }
                    } else {
                        for (Map.Entry<String, String> entry : material.textures().entrySet()) {
                            String materialKey = entry.getKey();

                            // Bedrock uses "*" for the particle texture
                            if ("particle".equals(materialKey)) {
                                materialKey = "*";
                            }

                            componentsBuilder.materialInstance(materialKey, createMaterialInstance(state, entry.getKey(), entry.getValue(), renderMethod, model, material.tinted(entry.getKey()) ? tintMethod : null));
                        }
                    }
                } else {
                    componentsBuilder.materialInstance("*", createMaterialInstance(PackUtil.getTextureName(key.toString()), renderMethod, model, null, false));
                    context.logger().warn("Could not find material for block {}", key);
                }

                // No properties exist on this state, so there's only one
                // blockstate that can exist. Update the base builder so that
                // the code that creates the component for the base block
                // persists everything we did above
                if (state.getProperties().isEmpty()) {
                    baseComponentBuilder = componentsBuilder;
                    continue;
                }

                List<String> conditions = new ArrayList<>();
                for (Property<?> property : state.getProperties()) {
                    String propValue = state.getValue(property).toString();
                    if (property instanceof EnumProperty<?>) {
                        propValue = "'" + propValue.toLowerCase() + "'";
                    }

                    conditions.add(String.format(STATE_CONDITION, property.getName(), propValue));
                }

                String condition = String.join(" && ", conditions);
                permutations.add(new CustomBlockPermutation(componentsBuilder.build(), condition));
            }

            builder.permutations(permutations);

            CustomBlockComponents.Builder componentsBuilder = baseComponentBuilder
                    .displayName("%" + block.getDescriptionId())
                    .friction(Math.min(1 - block.getFriction(), 0.9f))
                    .lightDampening(defaultState.getLightDampening())
                    .lightEmission(defaultState.getLightEmission())
                    .destructibleByMining(block.defaultDestroyTime() < 0 ? UNBREAKABLE_DESTROY_TIME : block.defaultDestroyTime()) // TODO: Check
                    .selectionBox(baseSelectionBox)
                    .collisionBoxes(baseCollisionBox);

            builder.components(componentsBuilder.build());

            CustomBlockData blockData = builder.build();
            try {
                event.register(blockData);
            } catch (IllegalArgumentException e) {
                context.logger().error("Failed to register block {}: {}", blockLocation, e.getMessage());
                continue;
            }

            int blockId = registry.getId(block);
            for (BlockState state : block.getStateDefinition().getPossibleStates()) {
                CustomBlockState.Builder stateBuilder = blockData.blockStateBuilder();
                for (Property<?> property : state.getProperties()) {
                    if (property instanceof IntegerProperty intProperty) {
                        stateBuilder.intProperty(property.getName(), state.getValue(intProperty));
                    } else if (property instanceof BooleanProperty booleanProperty) {
                        stateBuilder.booleanProperty(property.getName(), state.getValue(booleanProperty));
                    } else if (property instanceof EnumProperty<?> enumProperty) {
                        stateBuilder.stringProperty(enumProperty.getName(), state.getValue(enumProperty).getSerializedName());
                    } else {
                        // Same fallback as the property registration above; the block registers
                        // with the default value so this state's value doesn't vary on Bedrock
                        stateBuilder.stringProperty(property.getName(), stateValue(property, state));
                    }
                }

                PistonBehavior pistonBehavior = switch (state.getPistonPushReaction()) {
                    case PUSH_PULL -> PistonBehavior.PUSH_PULL;
                    case PUSH -> PistonBehavior.PUSH;
                    case POPPED -> PistonBehavior.POPPED;
                    case IMMOVEABLE -> PistonBehavior.IMMOVEABLE;
                    case IGNORE_ENTITY -> PistonBehavior.IGNORE_ENTITY;
                };

                CustomBlockState customBlockState = stateBuilder.build();
                JavaBlockState.Builder javaBlockStateBuilder = JavaBlockState.builder()
                        .identifier(BlockStateParser.serialize(state))
                        .javaId(Block.getId(state))
                        .blockHardness(block.defaultDestroyTime()) // TODO: Check
                        .canBreakWithHand(!state.requiresCorrectToolForDrops())
                        .waterlogged(!fluid && state.getFluidState().is(Fluids.WATER))
                        .stateGroupId(blockId)
                        .pistonBehavior(pistonBehavior.name());

                /*
                List<AABB> aabbs = collisionShape.toAabbs();
                JavaBoundingBox[] bbs = new JavaBoundingBox[aabbs.size()];
                for (int i = 0; i < aabbs.size(); i++) {
                    AABB aabb = aabbs.get(i);
                    bbs[i] = new JavaBoundingBox(aabb.minX, aabb.minY, aabb.minZ, aabb.maxX, aabb.maxY, aabb.maxZ);
                }

                javaBlockStateBuilder.collision(bbs);
                 */
                javaBlockStateBuilder.collision(new JavaBoundingBox[0]); // TODO

                event.registerOverride(javaBlockStateBuilder.build(), customBlockState);
            }
        }
    }

    @Nullable
    private ModelDefinition getModel(@NotNull PackContext<?> context, @NotNull Identifier blockLocation, @NotNull BlockState state) {
        StateDefinition definition = this.blockStates.get(blockLocation.toString());
        if (definition == null) {
            context.logger().warn("Missing blockstate for block {}", blockLocation);
            return null;
        }

        team.unnamed.creative.blockstate.BlockState packState = definition.state();

        // Check if we have a variant match
        MultiVariant multiVariant = matchState(state, packState.variants());
        if (multiVariant == null || multiVariant.variants().isEmpty()) {
            // No variant, check if we have a default
            multiVariant = packState.variants().get("");
        }

        // Try and match the state
        // TODO Handle multiple multipart matches since we only take the first match
        //      Will likely need to generate more geometry files and then alter bone visibility for each part
        if (multiVariant == null) {
            for (Selector selector : packState.multipart()) {
                // Ignore none conditions
                if (selector.condition() == Condition.NONE) {
                    continue;
                }

                List<Condition> conditions = new ArrayList<>();
                BiFunction<Boolean, Boolean, Boolean> comparator = (a, b) -> false;
                if (selector.condition() instanceof Condition.And andCondition) {
                    conditions.addAll(andCondition.conditions());
                    comparator = Boolean::logicalAnd;
                } else if (selector.condition() instanceof Condition.Or orCondition) {
                    conditions.addAll(orCondition.conditions());
                    comparator = Boolean::logicalOr;
                } else if (selector.condition() instanceof Condition.Match) {
                    conditions.add(selector.condition());
                }

                boolean first = true;
                boolean result = true;
                for (Condition condition : conditions) {
                    if (!(condition instanceof Condition.Match match)) {
                        context.logger().warn("Non match condition found in {}", blockLocation);
                        continue;
                    }

                    Property<?> foundProperty = null;
                    for (Property<?> property : state.getProperties()) {
                        if (property.getName().equals(match.key())) {
                            foundProperty = property;
                            break;
                        }
                    }

                    if (foundProperty == null) {
                        result = false;
                        continue;
                    }

                    boolean test = state.getValue(foundProperty).toString().equals(match.value().toString());
                    if (!first) {
                        result = comparator.apply(result, test);
                    } else {
                        result = test;
                        first = false;
                    }
                }

                if (result) {
                    multiVariant = selector.variant();
                    break;
                }
            }
        }

        // Get the default multipart variant if we have no match
        if (multiVariant == null) {
            Optional<Selector> selector = packState.multipart().stream().filter(multipart -> multipart.condition() == Condition.NONE).findFirst();
            if (selector.isPresent()) {
                multiVariant = selector.get().variant();
            }

            // LOGGER.warn("Missing multipart state conversion for block {} {}", blockLocation, state);
        }

        // We have a match! Now we need to find the model
        if (multiVariant != null && !multiVariant.variants().isEmpty()) {
            // Geometry and rotation come from the first variant, see TextureVariations for the rest
            Variant variant = multiVariant.variants().getFirst();
            Key modelKey = variant.model();

            Model model = definition.modelProvider().model(modelKey);
            if (model == null) {
                context.logger().warn("Missing model {} for block {}", modelKey, blockLocation);
            } else {
                return new ModelDefinition(model, multiVariant.variants());
            }
        }

        return null;
    }

    private static MultiVariant matchState(@NotNull BlockState state, @NotNull Map<String, MultiVariant> variants) {
        List<String> properties = new ArrayList<>();
        for (Property<?> property : state.getProperties()) {
            properties.add(property.getName() + "=" + state.getValue(property).toString().toLowerCase());
        }

        for (Map.Entry<String, MultiVariant> entry : variants.entrySet()) {
            String variant = entry.getKey();

            String[] property = variant.split(",");
            boolean match = true;
            for (String prop : property) {
                if (!properties.contains(prop)) {
                    match = false;
                    break;
                }
            }

            if (match) {
                return entry.getValue();
            }
        }

        return null;
    }

    /**
     * Gets the Bedrock render method for a block from the most transparent texture across all of its states.
     * <p>
     * Bedrock requires every material instance of a block to use the same render method,
     * including across permutations, so this is worked out once per block.
     * @see <a href="https://wiki.bedrock.dev/blocks/block-visuals-intro#render-methods">Render methods</a>
     *
     * @param block the block
     * @param stateModels the model for each block state
     * @param materials the materials to look up each model's textures in
     * @param textureTransparency the transparency of each non-opaque block texture
     * @return the render method
     */
    private static String getRenderMethod(@NotNull Block block, @NotNull Map<BlockState, Model> stateModels, @NotNull Materials materials, @NotNull Map<String, ImageUtil.Transparency> textureTransparency) {
        ImageUtil.Transparency transparency = ImageUtil.Transparency.OPAQUE;
        boolean occludes = true;
        boolean cross = false;

        for (Map.Entry<BlockState, Model> entry : stateModels.entrySet()) {
            // Distance-based methods draw every state opaque far away, so only use them if every state occludes
            occludes &= entry.getKey().canOcclude();

            Model model = entry.getValue();
            String parent = model.parent() == null ? null : model.parent().value();
            cross |= "block/cross".equals(parent) || "block/tinted_cross".equals(parent);

            Materials.Material material = materials.material(model.key().toString());
            if (material == null) {
                continue;
            }

            for (String texture : material.textures().values()) {
                ImageUtil.Transparency textureValue = textureTransparency.getOrDefault(texture, ImageUtil.Transparency.OPAQUE);
                if (textureValue.compareTo(transparency) > 0) {
                    transparency = textureValue;
                }
            }
        }

        if (transparency == ImageUtil.Transparency.TRANSLUCENT) {
            return "blend";
        }

        if (block instanceof LeavesBlock) {
            return "alpha_test_to_opaque";
        }

        if (transparency == ImageUtil.Transparency.CUTOUT) {
            return occludes ? "alpha_test_single_sided_to_opaque" : "alpha_test_single_sided"; // E.g. overlays, or plants and doors
        }

        return cross ? "alpha_test_single_sided" : "opaque";
    }

    /**
     * Add the material instances for a fluid block
     * <p>
     * Fluid textures are registered client side, so guess them from the particle texture.
     *
     * @param componentsBuilder the components builder to add the material instances to
     * @param material the fluid block model's material
     * @param renderMethod the render method of the block
     * @param model the fluid block model
     */
    private static void addFluidMaterials(@NotNull CustomBlockComponents.Builder componentsBuilder, @NotNull Materials.Material material, @NotNull String renderMethod, @NotNull Model model) {
        String still = material.textures().getOrDefault("particle", material.textures().values().iterator().next());
        String flow = still.endsWith("_still") ? still.substring(0, still.length() - 6) + "_flow" : still;

        String stillName = PackUtil.getTextureName(still);
        componentsBuilder.materialInstance("*", createMaterialInstance(PackUtil.getTextureName(flow), renderMethod, model, null, false));
        componentsBuilder.materialInstance("up", createMaterialInstance(stillName, renderMethod, model, null, false));
        componentsBuilder.materialInstance("down", createMaterialInstance(stillName, renderMethod, model, null, false));
    }

    /**
     * Creates the material instance for a texture slot of a block state, using its texture variations if it has any.
     */
    private MaterialInstance createMaterialInstance(@NotNull BlockState state, @NotNull String slot, @NotNull String texture,
                                                    @NotNull String renderMethod, @NotNull Model model, @Nullable String tintMethod) {
        String variationsId = this.textureVariations.variationsId(state, slot);
        return createMaterialInstance(variationsId != null ? variationsId : PackUtil.getTextureName(texture), renderMethod, model, tintMethod, variationsId != null);
    }

    private static MaterialInstance createMaterialInstance(@NotNull String texture, @NotNull String renderMethod, @NotNull Model model, @Nullable String tintMethod, boolean textureVariation) {
        return MaterialInstance.builder()
                .texture(texture)
                .renderMethod(renderMethod)
                .faceDimming(true)
                .ambientOcclusionExponent(model.ambientOcclusion() ? 1.0f : 0.0f)
                .tintMethod(tintMethod)
                // Without this the client always uses the first texture of a variations entry
                .textureVariation(textureVariation)
                .build();
    }

    private static void markTinted(@NotNull Map<String, ModelTexture> textures, @NotNull String key, @NotNull Set<String> tinted) {
        if (!tinted.add(key)) {
            return;
        }

        // Texture references the value of another texture
        ModelTexture value = textures.get(key);
        if (value != null && value.reference() != null) {
            markTinted(textures, value.reference(), tinted);
        }
    }

    @Nullable
    private static ModelTexture getModelTexture(@NotNull Map<String, ModelTexture> textures, @NotNull String key) {
        return getModelTexture(textures, key, new HashSet<>());
    }

    @Nullable
    private static ModelTexture getModelTexture(@NotNull Map<String, ModelTexture> textures, @NotNull String key, @NotNull Set<String> visited) {
        if (!visited.add(key)) {
            return null;
        }

        // Texture references the value of another texture
        ModelTexture value = textures.get(key);
        if (value != null && value.reference() != null) {
            return getModelTexture(textures, value.reference(), visited);
        }

        return value;
    }

    private static Map<String, ModelTexture> getTextures(@NotNull ModelTextures modelTextures) {
        Map<String, ModelTexture> textures = new HashMap<>(modelTextures.variables());
        textures.put("particle", modelTextures.particle());
        for (int i = 0; i < modelTextures.layers().size(); i++) {
            textures.put("layer" + i, modelTextures.layers().get(i));
        }

        return textures;
    }

    private boolean isUnitCube(Key parent) {
        if (parent == null) {
            return false;
        }
        return parent.namespace().equals("minecraft") && (parent.value().startsWith("block/cube") || parent.value().startsWith("block/orientable"));
    }

    /**
     * Get the face mapping for the given parent model.
     * This is due to some cube models having texture names bedrock doesn't understand.
     *
     * @param parent The parent model
     * @return The face mapping if any
     */
    private Map<String, String> getFaceMapping(Key parent) {
        // Destination <- Source
        Map<String, String> mapping = new HashMap<>();
//        {{
//            put("*", "particle");
//            put("up", "up");
//            put("down", "down");
//            put("north", "north");
//            put("south", "south");
//            put("west", "west");
//            put("east", "east");
//        }};

        // No parent, so return empty
        if (parent == null) {
            return mapping;
        }

        if ("block/cube_all".equals(parent.value())) {
            mapping.put("*", "all");
        } else if ("block/cube_bottom_top".equals(parent.value())) {
            mapping.put("*", "side");
            mapping.put("up", "top");
            mapping.put("down", "bottom");
            mapping.put("north", "side");
            mapping.put("south", "side");
            mapping.put("west", "side");
            mapping.put("east", "side");
        } else if ("block/cube_column".equals(parent.value())) {
            mapping.put("*", "side");
            mapping.put("up", "end");
            mapping.put("down", "end");
            mapping.put("north", "side");
            mapping.put("south", "side");
            mapping.put("west", "side");
            mapping.put("east", "side");
        }

        return mapping;
    }

    /**
     * Creates a box component from a Java shape, undoing the given variant rotation
     * since Bedrock re-applies it through the transformation component.
     *
     * @param shape the Java world-space shape
     * @param rotX the variant X rotation in degrees
     * @param rotY the variant Y rotation in degrees
     * @param selection whether this is a selection box. Selection boxes must stay within the block, while
     *                  collision boxes can go up to 1.5 blocks tall (e.g. walls).
     * @return the box component
     */
    private static BoxComponent createBoxComponent(VoxelShape shape, int rotX, int rotY, boolean selection) {
        if (shape.isEmpty()) {
            return BoxComponent.emptyBox();
        }

        float minX = 5;
        float minY = 5;
        float minZ = 5;
        float maxX = -5;
        float maxY = -5;
        float maxZ = -5;
        for (AABB worldBox : shape.toAabbs()) {
            AABB boundingBox = unrotate(worldBox, rotX, rotY);
            double offsetX = boundingBox.getXsize() * 0.5;
            double offsetY = boundingBox.getYsize() * 0.5;
            double offsetZ = boundingBox.getZsize() * 0.5;

            Vec3 center = boundingBox.getCenter();

            minX = Math.min(minX, (float) (center.x() - offsetX));
            minY = Math.min(minY, (float) (center.y() - offsetY));
            minZ = Math.min(minZ, (float) (center.z() - offsetZ));

            maxX = Math.max(maxX, (float) (center.x() + offsetX));
            maxY = Math.max(maxY, (float) (center.y() + offsetY));
            maxZ = Math.max(maxZ, (float) (center.z() + offsetZ));
        }
        minX = MathUtils.clamp(minX, 0, 1);
        minY = MathUtils.clamp(minY, 0, 1);
        minZ = MathUtils.clamp(minZ, 0, 1);
        maxX = MathUtils.clamp(maxX, 0, 1);
        maxY = MathUtils.clamp(maxY, 0, selection ? 1 : 1.5f);
        maxZ = MathUtils.clamp(maxZ, 0, 1);

        return new BoxComponent(
                16 * (1 - maxX) - 8,
                16 * minY,
                16 * minZ - 8,
                16 * (maxX - minX),
                16 * (maxY - minY),
                16 * (maxZ - minZ)
        );
    }

    private static <T extends Comparable<T>> List<T> defaultFirst(Property<T> property, BlockState state) {
        T defaultValue = state.getValue(property);
        List<T> values = new ArrayList<>(property.getPossibleValues());
        values.remove(defaultValue);
        values.addFirst(defaultValue);
        return values;
    }

    /**
     * Gets the serialized name of a property's value on a state, used when the property type
     * has no Bedrock equivalent and is registered as a string instead.
     *
     * @param property the property
     * @param state the state to read the value from
     * @return the serialized value
     */
    private static String stateValue(@NotNull Property<?> property, @NotNull BlockState state) {
        Object value = state.getValue(property);
        if (value instanceof StringRepresentable representable) {
            return representable.getSerializedName();
        }
        return value.toString();
    }

    /**
     * Applies the inverse of a Java blockstate variant rotation to a box.
     * Java applies X then Y, so we undo Y first, then X.
     */
    private static AABB unrotate(AABB box, int rotX, int rotY) {
        int yTurns = Math.floorMod(rotY / 90, 4);
        for (int i = 0; i < yTurns; i++) {
            // Inverse of Java's Y+90 (x, z) -> (1 - z, x)
            box = new AABB(box.minZ, box.minY, 1 - box.maxX, box.maxZ, box.maxY, 1 - box.minX);
        }

        int xTurns = Math.floorMod(rotX / 90, 4);
        for (int i = 0; i < xTurns; i++) {
            // Inverse of Java's X+90 (y, z) -> (z, 1 - y)
            box = new AABB(box.minX, 1 - box.maxZ, box.minY, box.maxX, 1 - box.minZ, box.maxY);
        }

        return box;
    }
}
