package org.geysermc.hydraulic.util;

import com.google.gson.JsonObject;
import net.kyori.adventure.key.Key;
import org.geysermc.pack.converter.type.model.ModelStitcher;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import team.unnamed.creative.base.CubeFace;
import team.unnamed.creative.base.Vector2Float;
import team.unnamed.creative.base.Vector3Float;
import team.unnamed.creative.model.Element;
import team.unnamed.creative.model.ElementFace;
import team.unnamed.creative.model.Model;
import team.unnamed.creative.model.ModelTexture;
import team.unnamed.creative.model.ModelTextures;
import team.unnamed.creative.texture.TextureUV;

import java.io.BufferedReader;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Converts the OBJ meshes a mod's models point at into model elements, so the blocks a mod builds
 * from OBJ files render on Bedrock like every other block. A mod that loads its block models as
 * OBJ files ships a model JSON with a loader field and no elements, because the mod builds the
 * mesh in its own code; without the elements the block renders as an empty model.
 * <p>
 * Most of the meshes are box-modelling exports: every face of a material group is axis aligned and
 * the group forms a convex shell, so the group maps onto one element whose bounds are the group's
 * bounding box, with one face per cube direction taken from the group's faces that lie in the
 * bounds' plane for that direction and the texture UVs taken from the mesh's own texture
 * coordinates.
 * <p>
 * A group that isn't box-shaped, EG a diagonal track piece or a round wheel, can't be a single
 * element without covering far more space than the mesh occupies, so it gets voxelized instead:
 * the mesh is cut into small cubes that follow its shape, which are merged into as few elements as
 * possible. Those elements get the material's texture over their whole surface, since the mesh's
 * own texture coordinates don't map onto the cut cubes.
 * <p>
 * Groups without a material and materials whose texture can't be resolved are skipped, so a mesh
 * that can't be converted at all still renders as far as it can.
 * <p>
 * The OBJ file is resolved relative to the mod's roots, and its material library next to it; the
 * {@code map_Kd} entries of the library are texture slot references ({@code #slot}) resolved
 * through the model's own and its parents' texture variables, the way the mod's OBJ loader
 * resolves them.
 */
public final class ObjModelUtil {
    // Java model space is 16 units per block, OBJ meshes are authored in block units
    private static final float BLOCK_SCALE = 16f;
    // Bedrock rejects a geometry whose boxes leave the block's bounds - (-0.875, -0.875, -0.875)
    // to (1.875, 1.875, 1.875) in block units, with the block filling 0..1 - or that stretch
    // more than MAX_SPAN model units along any axis. The output geometry sits at the block's
    // bottom centre, so x and z are shifted by -8 from Java's model space, which puts both
    // spaces within the same [-14, 30] range; see fitScale
    private static final float MIN_EXTENT = -14f;
    private static final float MAX_EXTENT = 30f;
    private static final float MAX_SPAN = 30f;
    // Faces of a group this far from a bounds plane still count as lying in it
    private static final float PLANE_TOLERANCE = 0.001f;
    // A voxelized group is cut into cubes of this many model units per side; small enough to
    // follow a diagonal or round mesh's shape and to keep small details, EG a gear's teeth that
    // only reach a unit past the disc they sit on, large enough to keep the cube count down
    private static final float VOXEL_SIZE = 1f;
    // A face this flat along one axis counts as lying in that axis's plane, so the group is
    // box-shaped; a face that varies along every axis is tilted and needs voxelizing
    private static final float AXIS_TOLERANCE = 0.01f;

    private ObjModelUtil() {
    }

    /**
     * Checks whether a model JSON is one of the mod's OBJ loader models, which creative can't
     * parse because the loader and mesh fields aren't part of the model format.
     *
     * @param json the raw model JSON
     * @return true if the model loads its geometry from an OBJ file
     */
    public static boolean isObjModel(@Nullable JsonObject json) {
        if (json == null) {
            return false;
        }

        return isObjLoader(json.get("loader")) && json.get("model") != null && json.get("model").isJsonPrimitive();
    }

    private static boolean isObjLoader(@Nullable com.google.gson.JsonElement loader) {
        if (loader == null || !loader.isJsonPrimitive()) {
            return false;
        }

        // The loader is namespaced, EG neoforge:obj, so match any loader whose name mentions obj
        return loader.getAsString().toLowerCase(Locale.ROOT).contains("obj");
    }

    /**
     * Builds the model an OBJ loader model should have, with one element per material group of
     * the mesh, or null if the mesh can't be read or has no convertible groups. The model keeps
     * the original's key, parent, and display, so stitching and geometry naming work as usual,
     * and carries the texture slots the mesh's materials resolve to, so the block's material is
     * built from them like any other model's.
     *
     * @param model the element-less OBJ loader model
     * @param json the model's raw JSON, with the loader and mesh fields
     * @param modRoots the mod's resource roots, to resolve the OBJ and material files against
     * @param provider the model provider, to resolve the model's parents' texture variables
     * @param logger the logger to report skipped meshes to
     * @return the rebuilt model, or null if the mesh has no convertible groups
     */
    @Nullable
    public static Model convert(@NotNull Model model, @NotNull JsonObject json, @NotNull Collection<Path> modRoots,
                                @NotNull ModelStitcher.Provider provider, @NotNull Logger logger) {
        String mesh = json.get("model").getAsString();
        // The mesh field is a namespaced path like create:models/block/foo/bar.obj
        int colon = mesh.indexOf(':');
        if (colon == -1) {
            return null;
        }

        String namespace = mesh.substring(0, colon);
        Path objFile = resolve(modRoots, "assets/" + namespace + "/" + mesh.substring(colon + 1));
        if (objFile == null) {
            logger.debug("Could not find the OBJ mesh {} of model {}", mesh, model.key());
            return null;
        }

        Mesh meshData;
        try (BufferedReader reader = Files.newBufferedReader(objFile)) {
            meshData = readMesh(reader);
        } catch (Exception e) {
            logger.debug("Failed to read the OBJ mesh {}", objFile, e);
            return null;
        }

        if (meshData.groups.isEmpty()) {
            return null;
        }

        // The loader flips the mesh's V coordinates into the model's top-left origin UV space
        boolean flipV = json.get("flip_v") != null && json.get("flip_v").isJsonPrimitive() && json.get("flip_v").getAsBoolean();

        // Texture slot -> texture, resolved through the model's parents the way the loader does
        Map<String, String> slots = resolveSlots(model, provider);

        Map<String, String> materialTextures = readMaterialTextures(objFile, meshData, slots, logger);

        List<Element> elements = new ArrayList<>();
        Map<String, ModelTexture> variables = new LinkedHashMap<>();
        // Bedrock bounds the whole geometry, not each group, and every group of one mesh shares
        // one geometry, so the scale is worked out once from every group's combined bounds and
        // applied to all of them; scaling each group on its own would pull the mesh apart
        float scale = fitScale(meshData, materialTextures);
        for (Map.Entry<String, List<Face>> entry : meshData.groups.entrySet()) {
            String texture = materialTextures.get(entry.getKey());
            if (texture == null) {
                // The material has no texture the model knows, so its faces would render with a
                // missing texture; skip the group rather than guess
                continue;
            }

            // Each material gets its own texture slot, named after the material, so the block's
            // material instances match the element faces that use them. The texture is already a
            // namespaced location, EG create:block/valve_handle, so key it as-is
            String slot = "obj_" + entry.getKey();
            variables.put(slot, ModelTexture.ofKey(Key.key(texture)));

            if (isBoxShaped(entry.getValue())) {
                Element element = buildElement(entry.getValue(), slot, flipV, scale);
                if (element != null) {
                    elements.add(element);
                }
            } else {
                elements.addAll(voxelize(entry.getValue(), slot, scale));
            }
        }

        if (elements.isEmpty()) {
            logger.debug("No convertible material groups in the OBJ mesh {} of model {}", mesh, model.key());
            return null;
        }

        return Model.model()
            .key(model.key())
            // Keep the parent and display of the original, as the stitched model carries them
            // into the geometry and the item's display transforms
            .parent(model.parent())
            .display(model.display())
            .ambientOcclusion(model.ambientOcclusion())
            .elements(elements)
            .textures(ModelTextures.builder()
                .variables(variables)
                .build())
            .build();
    }

    @Nullable
    private static Path resolve(@NotNull Collection<Path> roots, String file) {
        for (Path root : roots) {
            Path resolved = root.resolve(file.replace('/', root.getFileSystem().getSeparator().charAt(0)));
            if (Files.isRegularFile(resolved)) {
                return resolved;
            }
        }

        return null;
    }

    /**
     * Resolves the model's texture slots to their textures, walking the model's parents the way
     * Java resolves a model's texture variables. A slot whose value references another slot is
     * followed to its texture.
     */
    @NotNull
    private static Map<String, String> resolveSlots(@NotNull Model model, @NotNull ModelStitcher.Provider provider) {
        return PackUtil.resolveTextureSlots(model, provider);
    }

    /**
     * Reads the material library the mesh references and maps each material the mesh uses to its
     * texture. The library's {@code map_Kd} entries are slot references resolved through the
     * model's texture slots; a material whose entry is missing or unresolvable is left out, so
     * its faces are skipped.
     */
    @NotNull
    private static Map<String, String> readMaterialTextures(@NotNull Path objFile, @NotNull Mesh mesh,
                                                            @NotNull Map<String, String> slots, @NotNull Logger logger) {
        Map<String, String> textures = new LinkedHashMap<>();
        if (mesh.mtlFile == null) {
            return textures;
        }

        Path mtlFile = objFile.getParent().resolve(mesh.mtlFile);
        Map<String, String> materialMaps = new LinkedHashMap<>();
        try (BufferedReader reader = Files.newBufferedReader(mtlFile)) {
            String material = null;
            String line;
            while ((line = reader.readLine()) != null) {
                line = line.trim();
                if (line.startsWith("newmtl ")) {
                    material = line.substring(7).trim();
                } else if (material != null && line.startsWith("map_Kd ")) {
                    materialMaps.put(material, line.substring(7).trim());
                }
            }
        } catch (Exception e) {
            logger.debug("Failed to read the material library {}", mtlFile, e);
            return textures;
        }

        for (String material : mesh.groups.keySet()) {
            String map = materialMaps.get(material);
            if (map == null) {
                continue;
            }

            // The map is a slot reference like #casing_1, resolved through the model's textures
            String slot = map.startsWith("#") ? map.substring(1) : map;
            String texture = slots.get(slot);
            if (texture != null) {
                textures.put(material, texture);
            }
        }

        return textures;
    }

    /**
     * Checks whether a group is box-shaped: every face lies in an axis-aligned plane, so the
     * group's faces bound an axis-aligned box and its bounding box represents its shape. A
     * diagonal or round mesh has faces that aren't axis aligned and needs voxelizing instead.
     */
    private static boolean isBoxShaped(@NotNull List<Face> faces) {
        for (Face face : faces) {
            float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE, minZ = Float.MAX_VALUE;
            float maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE, maxZ = -Float.MAX_VALUE;
            for (int[] index : face.vertices) {
                Vector3Float vertex = face.mesh.vertices.get(index[0]);
                minX = Math.min(minX, vertex.x());
                maxX = Math.max(maxX, vertex.x());
                minY = Math.min(minY, vertex.y());
                maxY = Math.max(maxY, vertex.y());
                minZ = Math.min(minZ, vertex.z());
                maxZ = Math.max(maxZ, vertex.z());
            }

            float spanX = maxX - minX, spanY = maxY - minY, spanZ = maxZ - minZ;
            float flat = Math.min(spanX, Math.min(spanY, spanZ));
            // A face lies in an axis-aligned plane when it's flat along one axis; the other two
            // spans can be anything, since the face still lies in that axis's plane
            if (flat > AXIS_TOLERANCE) {
                return false;
            }
        }

        return true;
    }

    /**
     * Works out the scale that fits the mesh's bounds into the range Bedrock accepts for a
     * geometry: every axis has to stay within {@link #MIN_EXTENT} to {@link #MAX_EXTENT} and
     * span at most {@link #MAX_SPAN} model units. Groups whose material can't resolve a texture
     * are left out, since they never become elements.
     *
     * @return the scale to convert the mesh's groups with, at most 1
     */
    private static float fitScale(@NotNull Mesh mesh, @NotNull Map<String, String> materialTextures) {
        float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE, minZ = Float.MAX_VALUE;
        float maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE, maxZ = -Float.MAX_VALUE;
        boolean any = false;
        for (Map.Entry<String, List<Face>> entry : mesh.groups.entrySet()) {
            if (materialTextures.get(entry.getKey()) == null) {
                continue;
            }

            for (Face face : entry.getValue()) {
                for (int[] index : face.vertices) {
                    Vector3Float vertex = face.mesh.vertices.get(index[0]);
                    minX = Math.min(minX, vertex.x());
                    minY = Math.min(minY, vertex.y());
                    minZ = Math.min(minZ, vertex.z());
                    maxX = Math.max(maxX, vertex.x());
                    maxY = Math.max(maxY, vertex.y());
                    maxZ = Math.max(maxZ, vertex.z());
                    any = true;
                }
            }
        }

        if (!any) {
            return 1f;
        }

        float scale = 1f;
        scale = Math.min(scale, fitAxis(minX, maxX));
        scale = Math.min(scale, fitAxis(minY, maxY));
        scale = Math.min(scale, fitAxis(minZ, maxZ));
        return scale;
    }

    /**
     * Works out the scale that keeps one axis within Bedrock's bounds: the axis' far end and
     * its span both have to fit, and an axis that reaches below the block has to clear
     * {@link #MIN_EXTENT} as well.
     */
    private static float fitAxis(float min, float max) {
        float scale = 1f;
        float span = (max - min) * BLOCK_SCALE;
        if (span > MAX_SPAN) {
            scale = MAX_SPAN / span;
        }

        if (min < 0) {
            scale = Math.min(scale, MIN_EXTENT / (min * BLOCK_SCALE));
        }

        if (max > 0) {
            scale = Math.min(scale, MAX_EXTENT / (max * BLOCK_SCALE));
        }

        return scale;
    }

    /**
     * Builds the element for one material group: the group's bounding box becomes the element's
     * bounds, and each cube direction gets the group's faces that lie in the bounds' plane for
     * that direction, with the UVs taken from the mesh's texture coordinates.
     *
     * @param scale the scale the mesh's bounds are converted with, see {@link #fitScale}
     * @return the element, or null if the group has no faces that lie in a bounds plane
     */
    @Nullable
    private static Element buildElement(@NotNull List<Face> faces, @NotNull String slot, boolean flipV, float scale) {
        float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE, minZ = Float.MAX_VALUE;
        float maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE, maxZ = -Float.MAX_VALUE;
        for (Face face : faces) {
            for (int[] index : face.vertices) {
                Vector3Float vertex = face.mesh.vertices.get(index[0]);
                minX = Math.min(minX, vertex.x());
                minY = Math.min(minY, vertex.y());
                minZ = Math.min(minZ, vertex.z());
                maxX = Math.max(maxX, vertex.x());
                maxY = Math.max(maxY, vertex.y());
                maxZ = Math.max(maxZ, vertex.z());
            }
        }

        // OBJ meshes are authored in block units, so scale them into Java's 16-unit model space
        // with the mesh-wide scale, then clamp in case float rounding still overshoots. The
        // clamp keeps the element's shape but not its exact size, which beats dropping the whole
        // group. The raw bounds are kept for classifying the faces below, since those are still
        // in the mesh's own units
        float rawMinX = minX, rawMinY = minY, rawMinZ = minZ;
        float rawMaxX = maxX, rawMaxY = maxY, rawMaxZ = maxZ;
        minX = clamp(minX * BLOCK_SCALE * scale);
        minY = clamp(minY * BLOCK_SCALE * scale);
        minZ = clamp(minZ * BLOCK_SCALE * scale);
        maxX = clamp(maxX * BLOCK_SCALE * scale);
        maxY = clamp(maxY * BLOCK_SCALE * scale);
        maxZ = clamp(maxZ * BLOCK_SCALE * scale);

        Vector3Float from = new Vector3Float(minX, minY, minZ);
        Vector3Float to = new Vector3Float(maxX, maxY, maxZ);

        Map<CubeFace, ElementFace> cubeFaces = new EnumMap<>(CubeFace.class);
        for (Face face : faces) {
            // Work out which bounds plane the face lies in, if any: a face lies in a plane when
            // its extent along one axis is flat
            float fMinX = Float.MAX_VALUE, fMaxX = -Float.MAX_VALUE;
            float fMinY = Float.MAX_VALUE, fMaxY = -Float.MAX_VALUE;
            float fMinZ = Float.MAX_VALUE, fMaxZ = -Float.MAX_VALUE;
            for (int[] index : face.vertices) {
                Vector3Float vertex = face.mesh.vertices.get(index[0]);
                fMinX = Math.min(fMinX, vertex.x());
                fMaxX = Math.max(fMaxX, vertex.x());
                fMinY = Math.min(fMinY, vertex.y());
                fMaxY = Math.max(fMaxY, vertex.y());
                fMinZ = Math.min(fMinZ, vertex.z());
                fMaxZ = Math.max(fMaxZ, vertex.z());
            }

            // The face's side of the bounds is worked out from the raw bounds, since the face's
            // coordinates are still in the mesh's own units
            float spanX = fMaxX - fMinX, spanY = fMaxY - fMinY, spanZ = fMaxZ - fMinZ;
            CubeFace cubeFace = null;
            if (spanX < PLANE_TOLERANCE) {
                cubeFace = fMinX < (rawMinX + rawMaxX) / 2 ? CubeFace.WEST : CubeFace.EAST;
            } else if (spanY < PLANE_TOLERANCE) {
                cubeFace = fMinY < (rawMinY + rawMaxY) / 2 ? CubeFace.DOWN : CubeFace.UP;
            } else if (spanZ < PLANE_TOLERANCE) {
                cubeFace = fMinZ < (rawMinZ + rawMaxZ) / 2 ? CubeFace.NORTH : CubeFace.SOUTH;
            }

            if (cubeFace == null || cubeFaces.containsKey(cubeFace)) {
                // The face doesn't lie in a bounds plane, or the direction already has one; the
                // first face wins so a mesh with several layers per direction stays deterministic
                continue;
            }

            TextureUV uv = faceUv(face, flipV);
            if (uv == null) {
                continue;
            }

            cubeFaces.put(cubeFace, ElementFace.face(uv, "#" + slot, cubeFace, 0, ElementFace.DEFAULT_TINT_INDEX));
        }

        if (cubeFaces.isEmpty()) {
            return null;
        }

        return Element.element()
            .from(from)
            .to(to)
            .faces(cubeFaces)
            .build();
    }

    /**
     * Builds the elements for a group that isn't box-shaped by cutting its mesh into small cubes
     * that follow its shape, then merging neighbouring cubes into as few elements as possible. The
     * elements get the material's texture over their whole surface, since the mesh's own texture
     * coordinates don't map onto the cut cubes.
     *
     * @param scale the scale the mesh's bounds are converted with, see {@link #fitScale}
     * @return the elements, empty if the group has no vertices
     */
    @NotNull
    private static List<Element> voxelize(@NotNull List<Face> faces, @NotNull String slot, float scale) {
        // The mesh's bounds in model space, scaled with the mesh-wide scale so every group of
        // the mesh lands in the same place
        float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE, minZ = Float.MAX_VALUE;
        float maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE, maxZ = -Float.MAX_VALUE;
        for (Face face : faces) {
            for (int[] index : face.vertices) {
                Vector3Float vertex = face.mesh.vertices.get(index[0]);
                minX = Math.min(minX, vertex.x());
                maxX = Math.max(maxX, vertex.x());
                minY = Math.min(minY, vertex.y());
                maxY = Math.max(maxY, vertex.y());
                minZ = Math.min(minZ, vertex.z());
                maxZ = Math.max(maxZ, vertex.z());
            }
        }

        float fromX = clamp(minX * BLOCK_SCALE * scale);
        float fromY = clamp(minY * BLOCK_SCALE * scale);
        float fromZ = clamp(minZ * BLOCK_SCALE * scale);
        float toX = clamp(maxX * BLOCK_SCALE * scale);
        float toY = clamp(maxY * BLOCK_SCALE * scale);
        float toZ = clamp(maxZ * BLOCK_SCALE * scale);

        int stepsX = Math.max(1, Math.round((toX - fromX) / VOXEL_SIZE));
        int stepsY = Math.max(1, Math.round((toY - fromY) / VOXEL_SIZE));
        int stepsZ = Math.max(1, Math.round((toZ - fromZ) / VOXEL_SIZE));
        float stepX = (toX - fromX) / stepsX;
        float stepY = (toY - fromY) / stepsY;
        float stepZ = (toZ - fromZ) / stepsZ;

        Set<Long> voxels = new HashSet<>();
        for (Face face : faces) {
            // Fan-triangulate the face, which can have any number of corners
            for (int i = 1; i + 1 < face.vertices.size(); i++) {
                markVoxels(voxels, face, face.vertices.get(0)[0], face.vertices.get(i)[0], face.vertices.get(i + 1)[0],
                    BLOCK_SCALE * scale, fromX, fromY, fromZ, stepX, stepY, stepZ, stepsX, stepsY, stepsZ);
            }
        }

        if (voxels.isEmpty()) {
            return Collections.emptyList();
        }

        // The mesh's full UV span, so each voxel can take the part of the texture its position
        // on the face maps to rather than repeating the whole texture on every cube
        float minU = Float.MAX_VALUE, maxU = -Float.MAX_VALUE;
        float minV = Float.MAX_VALUE, maxV = -Float.MAX_VALUE;
        for (Face face : faces) {
            for (int[] index : face.vertices) {
                if (index[1] == -1) {
                    continue;
                }
                Vector2Float uv = face.mesh.uvs.get(index[1]);
                minU = Math.min(minU, uv.x());
                maxU = Math.max(maxU, uv.x());
                minV = Math.min(minV, uv.y());
                maxV = Math.max(maxV, uv.y());
            }
        }
        boolean hasUv = maxU > minU && maxV > minV;

        // Merge the voxels into runs along each axis, so a flat wall becomes one element per run
        // instead of one per cube
        List<int[]> boxes = mergeRuns(voxels, stepsX, stepsY, stepsZ);
        List<Element> elements = new ArrayList<>(boxes.size());
        for (int[] box : boxes) {
            float x0 = fromX + box[0] * stepX;
            float y0 = fromY + box[1] * stepY;
            float z0 = fromZ + box[2] * stepZ;
            float x1 = fromX + (box[0] + box[3]) * stepX;
            float y1 = fromY + (box[1] + box[4]) * stepY;
            float z1 = fromZ + (box[2] + box[5]) * stepZ;

            Map<CubeFace, ElementFace> elementFaces = facesOf(new EnumMap<>(CubeFace.class), slot);
            if (hasUv) {
                for (CubeFace cubeFace : CubeFace.values()) {
                    float uFrom, uTo, vFrom, vTo;
                    switch (cubeFace) {
                        case NORTH, SOUTH -> {
                            uFrom = (x0 - fromX) / (toX - fromX);
                            uTo = (x1 - fromX) / (toX - fromX);
                            vFrom = (y0 - fromY) / (toY - fromY);
                            vTo = (y1 - fromY) / (toY - fromY);
                        }
                        case EAST, WEST -> {
                            uFrom = (z0 - fromZ) / (toZ - fromZ);
                            uTo = (z1 - fromZ) / (toZ - fromZ);
                            vFrom = (y0 - fromY) / (toY - fromY);
                            vTo = (y1 - fromY) / (toY - fromY);
                        }
                        case UP, DOWN -> {
                            uFrom = (x0 - fromX) / (toX - fromX);
                            uTo = (x1 - fromX) / (toX - fromX);
                            vFrom = (z0 - fromZ) / (toZ - fromZ);
                            vTo = (z1 - fromZ) / (toZ - fromZ);
                        }
                        default -> {
                            continue;
                        }
                    }

                    TextureUV uv = TextureUV.uv(
                            minU + (maxU - minU) * uFrom,
                            minV + (maxV - minV) * vFrom,
                            minU + (maxU - minU) * uTo,
                            minV + (maxV - minV) * vTo
                    );
                    elementFaces.put(cubeFace, ElementFace.face(uv, "#" + slot, cubeFace, 0, ElementFace.DEFAULT_TINT_INDEX));
                }
            }

            elements.add(Element.element()
                .from(new Vector3Float(x0, y0, z0))
                .to(new Vector3Float(x1, y1, z1))
                .faces(elementFaces)
                .build());
        }

        return elements;
    }

    /**
     * Marks the voxels a triangle passes through, so a thin diagonal beam produces a line of
     * cubes instead of filling its whole bounding box. The mesh's vertices are in block units,
     * so they're scaled into model space with the same factor the voxel grid uses.
     */
    private static void markVoxels(@NotNull Set<Long> voxels, @NotNull Face face, int aIndex, int bIndex, int cIndex,
                                   float vertexScale, float fromX, float fromY, float fromZ,
                                   float stepX, float stepY, float stepZ,
                                   int stepsX, int stepsY, int stepsZ) {
        Vector3Float va = face.mesh.vertices.get(aIndex);
        Vector3Float vb = face.mesh.vertices.get(bIndex);
        Vector3Float vc = face.mesh.vertices.get(cIndex);
        // Scale the triangle's vertices into model space, the way the voxel grid's bounds are
        Vector3Float a = new Vector3Float(va.x() * vertexScale, va.y() * vertexScale, va.z() * vertexScale);
        Vector3Float b = new Vector3Float(vb.x() * vertexScale, vb.y() * vertexScale, vb.z() * vertexScale);
        Vector3Float c = new Vector3Float(vc.x() * vertexScale, vc.y() * vertexScale, vc.z() * vertexScale);

        // Narrow the candidate voxels to the ones the triangle's bounds can reach
        float triMinX = Math.min(a.x(), Math.min(b.x(), c.x()));
        float triMaxX = Math.max(a.x(), Math.max(b.x(), c.x()));
        float triMinY = Math.min(a.y(), Math.min(b.y(), c.y()));
        float triMaxY = Math.max(a.y(), Math.max(b.y(), c.y()));
        float triMinZ = Math.min(a.z(), Math.min(b.z(), c.z()));
        float triMaxZ = Math.max(a.z(), Math.max(b.z(), c.z()));

        int startX = Math.max(0, (int) Math.floor((triMinX - fromX) / stepX));
        int endX = Math.min(stepsX - 1, (int) Math.ceil((triMaxX - fromX) / stepX) - 1);
        int startY = Math.max(0, (int) Math.floor((triMinY - fromY) / stepY));
        int endY = Math.min(stepsY - 1, (int) Math.ceil((triMaxY - fromY) / stepY) - 1);
        int startZ = Math.max(0, (int) Math.floor((triMinZ - fromZ) / stepZ));
        int endZ = Math.min(stepsZ - 1, (int) Math.ceil((triMaxZ - fromZ) / stepZ) - 1);

        for (int x = startX; x <= endX; x++) {
            float voxelMinX = fromX + x * stepX;

            for (int y = startY; y <= endY; y++) {
                float voxelMinY = fromY + y * stepY;

                for (int z = startZ; z <= endZ; z++) {
                    float voxelMinZ = fromZ + z * stepZ;

                    if (overlapsTriangle(a, b, c, voxelMinX, voxelMinY, voxelMinZ,
                        voxelMinX + stepX, voxelMinY + stepY, voxelMinZ + stepZ)) {
                        voxels.add(voxelKey(x, y, z, stepsY, stepsZ));
                    }
                }
            }
        }
    }

    /**
     * Checks whether a triangle and an axis-aligned box overlap, using the separating axis
     * theorem: the box's face normals, the triangle's normal, and the cross product of each
     * triangle edge with each box edge direction. The last set catches a diagonal beam threading
     * between box corners, which the coordinate axes alone would let through.
     */
    private static boolean overlapsTriangle(Vector3Float a, Vector3Float b, Vector3Float c,
                                            float minX, float minY, float minZ, float maxX, float maxY, float maxZ) {
        float ex = (maxX - minX) / 2, ey = (maxY - minY) / 2, ez = (maxZ - minZ) / 2;
        float boxCX = minX + ex, boxCY = minY + ey, boxCZ = minZ + ez;

        float abX = b.x() - a.x(), abY = b.y() - a.y(), abZ = b.z() - a.z();
        float bcX = c.x() - b.x(), bcY = c.y() - b.y(), bcZ = c.z() - b.z();
        float caX = a.x() - c.x(), caY = a.y() - c.y(), caZ = a.z() - c.z();
        float acX = -caX, acY = -caY, acZ = -caZ;
        // The triangle's normal
        float nx = abY * acZ - abZ * acY;
        float ny = abZ * acX - abX * acZ;
        float nz = abX * acY - abY * acX;

        // The box's face normals, then the triangle's normal, then each triangle edge crossed with
        // each box edge direction; the box's edges are the coordinate axes, so each cross product
        // picks out two of the edge's components
        return axisOverlaps(a, b, c, boxCX, boxCY, boxCZ, ex, ey, ez, 1, 0, 0)
            && axisOverlaps(a, b, c, boxCX, boxCY, boxCZ, ex, ey, ez, 0, 1, 0)
            && axisOverlaps(a, b, c, boxCX, boxCY, boxCZ, ex, ey, ez, 0, 0, 1)
            && axisOverlaps(a, b, c, boxCX, boxCY, boxCZ, ex, ey, ez, nx, ny, nz)
            && axisOverlaps(a, b, c, boxCX, boxCY, boxCZ, ex, ey, ez, 0, abZ, -abY)
            && axisOverlaps(a, b, c, boxCX, boxCY, boxCZ, ex, ey, ez, -abZ, 0, abX)
            && axisOverlaps(a, b, c, boxCX, boxCY, boxCZ, ex, ey, ez, abY, -abX, 0)
            && axisOverlaps(a, b, c, boxCX, boxCY, boxCZ, ex, ey, ez, 0, bcZ, -bcY)
            && axisOverlaps(a, b, c, boxCX, boxCY, boxCZ, ex, ey, ez, -bcZ, 0, bcX)
            && axisOverlaps(a, b, c, boxCX, boxCY, boxCZ, ex, ey, ez, bcY, -bcX, 0)
            && axisOverlaps(a, b, c, boxCX, boxCY, boxCZ, ex, ey, ez, 0, caZ, -caY)
            && axisOverlaps(a, b, c, boxCX, boxCY, boxCZ, ex, ey, ez, -caZ, 0, caX)
            && axisOverlaps(a, b, c, boxCX, boxCY, boxCZ, ex, ey, ez, caY, -caX, 0);
    }

    /**
     * Checks whether the projections of a triangle and a box onto the given axis overlap. A zero
     * axis, which a degenerate triangle's cross products can produce, can never separate the two
     * shapes.
     */
    private static boolean axisOverlaps(Vector3Float a, Vector3Float b, Vector3Float c,
                                        float boxCX, float boxCY, float boxCZ,
                                        float ex, float ey, float ez,
                                        float axisX, float axisY, float axisZ) {
        float pa = a.x() * axisX + a.y() * axisY + a.z() * axisZ;
        float pb = b.x() * axisX + b.y() * axisY + b.z() * axisZ;
        float pc = c.x() * axisX + c.y() * axisY + c.z() * axisZ;
        float triMin = Math.min(pa, Math.min(pb, pc));
        float triMax = Math.max(pa, Math.max(pb, pc));
        float boxCenter = boxCX * axisX + boxCY * axisY + boxCZ * axisZ;
        float boxRadius = ex * Math.abs(axisX) + ey * Math.abs(axisY) + ez * Math.abs(axisZ);
        return boxCenter - boxRadius <= triMax && boxCenter + boxRadius >= triMin;
    }

    /**
     * Merges the marked voxels into axis-aligned boxes: each voxel is grown into the longest run
     * it can extend along each axis, as long as every voxel it would claim is one the mesh marks
     * and no earlier box claimed, so the boxes tile the marked voxels exactly and never swallow
     * the empty space inside a hollow mesh.
     *
     * @return the boxes as {@code [x, y, z, sizeX, sizeY, sizeZ]} in voxel steps
     */
    @NotNull
    private static List<int[]> mergeRuns(@NotNull Set<Long> voxels, int stepsX, int stepsY, int stepsZ) {
        boolean[][][] taken = new boolean[stepsX][stepsY][stepsZ];
        List<int[]> boxes = new ArrayList<>(voxels.size());
        for (long key : voxels) {
            int[] coords = voxelCoords(key, stepsY, stepsZ);
            int x = coords[0], y = coords[1], z = coords[2];
            if (taken[x][y][z]) {
                continue;
            }

            // Grow along X while the next voxel is free
            int sizeX = 1;
            while (x + sizeX < stepsX && free(voxels, taken, stepsY, stepsZ, x + sizeX, y, z, 1, 1, 1)) {
                sizeX++;
            }

            // Grow along Y, then Z, each time checking the whole new slab, since it covers more
            // than one voxel once the box has grown along the earlier axes
            int sizeY = 1;
            while (y + sizeY < stepsY && free(voxels, taken, stepsY, stepsZ, x, y + sizeY, z, sizeX, 1, 1)) {
                sizeY++;
            }

            int sizeZ = 1;
            while (z + sizeZ < stepsZ && free(voxels, taken, stepsY, stepsZ, x, y, z + sizeZ, sizeX, sizeY, 1)) {
                sizeZ++;
            }

            for (int dx = 0; dx < sizeX; dx++) {
                for (int dy = 0; dy < sizeY; dy++) {
                    for (int dz = 0; dz < sizeZ; dz++) {
                        taken[x + dx][y + dy][z + dz] = true;
                    }
                }
            }

            boxes.add(new int[]{x, y, z, sizeX, sizeY, sizeZ});
        }

        return boxes;
    }

    /**
     * Checks whether every voxel the box would claim is one of the mesh's and still unclaimed,
     * so a run grows only over voxels the mesh marks and never into a box grown earlier.
     */
    private static boolean free(@NotNull Set<Long> voxels, @NotNull boolean[][][] taken,
                                int stepsY, int stepsZ, int x, int y, int z, int sizeX, int sizeY, int sizeZ) {
        for (int dx = 0; dx < sizeX; dx++) {
            for (int dy = 0; dy < sizeY; dy++) {
                for (int dz = 0; dz < sizeZ; dz++) {
                    if (taken[x + dx][y + dy][z + dz]
                        || !voxels.contains(voxelKey(x + dx, y + dy, z + dz, stepsY, stepsZ))) {
                        return false;
                    }
                }
            }
        }

        return true;
    }

    private static long voxelKey(int x, int y, int z, int stepsY, int stepsZ) {
        return (long) x * stepsY * stepsZ + (long) y * stepsZ + z;
    }

    private static int[] voxelCoords(long key, int stepsY, int stepsZ) {
        int z = (int) (key % stepsZ);
        int y = (int) ((key / stepsZ) % stepsY);
        int x = (int) (key / ((long) stepsY * stepsZ));
        return new int[]{x, y, z};
    }

    /**
     * Builds the faces of a voxelized cube: the material's texture over the whole surface, one
     * face per cube direction.
     */
    @NotNull
    private static Map<CubeFace, ElementFace> facesOf(@NotNull Map<CubeFace, ElementFace> faces, @NotNull String slot) {
        TextureUV uv = TextureUV.uv(0, 0, 1, 1);
        for (CubeFace cubeFace : CubeFace.values()) {
            faces.put(cubeFace, ElementFace.face(uv, "#" + slot, cubeFace, 0, ElementFace.DEFAULT_TINT_INDEX));
        }

        return faces;
    }

    /**
     * Builds the texture UV of a face from its texture coordinates. The UVs of a box-modelling
     * face form a corner-aligned rectangle, so the UV is the rectangle the face's corners span.
     */
    @Nullable
    private static TextureUV faceUv(@NotNull Face face, boolean flipV) {
        float minU = Float.MAX_VALUE, maxU = -Float.MAX_VALUE;
        float minV = Float.MAX_VALUE, maxV = -Float.MAX_VALUE;
        boolean any = false;
        for (int[] index : face.vertices) {
            Vector2Float uv = index[1] == -1 ? null : face.mesh.uvs.get(index[1]);
            if (uv == null) {
                continue;
            }

            any = true;
            minU = Math.min(minU, uv.x());
            maxU = Math.max(maxU, uv.x());
            minV = Math.min(minV, uv.y());
            maxV = Math.max(maxV, uv.y());
        }

        if (!any) {
            return null;
        }

        // Java's UV space has its origin at the top-left of the texture, OBJ's at the bottom-left
        float v1 = flipV ? 1 - maxV : minV;
        float v2 = flipV ? 1 - minV : maxV;
        return TextureUV.uv(minU, v1, maxU, v2);
    }

    /**
     * Reads an OBJ file into its vertices, texture coordinates, and the faces of each material
     * group, in the order the groups first appear.
     */
    @NotNull
    private static Mesh readMesh(@NotNull BufferedReader reader) throws Exception {
        List<Vector3Float> vertices = new ArrayList<>();
        List<Vector2Float> uvs = new ArrayList<>();
        Map<String, List<Face>> groups = new LinkedHashMap<>();
        String mtlFile = null;
        String currentGroup = null;

        // The faces reference the mesh's vertex and UV arrays, so build the mesh first and fill
        // its groups as the faces are read
        Mesh mesh = new Mesh(vertices, uvs, groups, null);

        String line;
        while ((line = reader.readLine()) != null) {
            line = line.trim();
            if (line.startsWith("v ")) {
                String[] parts = line.split("\\s+");
                vertices.add(new Vector3Float(
                    Float.parseFloat(parts[1]),
                    Float.parseFloat(parts[2]),
                    Float.parseFloat(parts[3])
                ));
            } else if (line.startsWith("vt ")) {
                String[] parts = line.split("\\s+");
                uvs.add(new Vector2Float(
                    parts.length > 1 ? Float.parseFloat(parts[1]) : 0,
                    parts.length > 2 ? Float.parseFloat(parts[2]) : 0
                ));
            } else if (line.startsWith("mtllib ")) {
                mtlFile = line.substring(7).trim();
            } else if (line.startsWith("usemtl ")) {
                currentGroup = line.substring(7).trim();
            } else if (line.startsWith("f ")) {
                if (currentGroup == null) {
                    // A face without a material, EG a bounding box group; skip it
                    continue;
                }

                Face face = parseFace(line.substring(2).trim(), vertices.size(), uvs.size(), mesh);
                if (face != null) {
                    groups.computeIfAbsent(currentGroup, k -> new ArrayList<>()).add(face);
                }
            }
        }

        mesh.mtlFile = mtlFile;
        return mesh;
    }

    /**
     * Parses one face line into a face. Faces are given as v, v/vt, v//vn, or v/vt/vn indices,
     * which are 1-based and may be negative (relative to the end of the array).
     */
    @Nullable
    private static Face parseFace(@NotNull String line, int vertexCount, int uvCount, @NotNull Mesh mesh) {
        String[] parts = line.split("\\s+");
        if (parts.length < 3) {
            return null;
        }

        List<int[]> vertices = new ArrayList<>(parts.length);
        for (String part : parts) {
            String[] indices = part.split("/");
            int[] vertex = new int[2];
            vertex[0] = resolveIndex(indices[0], vertexCount);
            vertex[1] = indices.length > 1 && !indices[1].isEmpty() ? resolveIndex(indices[1], uvCount) : -1;
            vertices.add(vertex);
        }

        return new Face(vertices, mesh);
    }

    private static int resolveIndex(@NotNull String index, int count) {
        int value = Integer.parseInt(index);
        // Negative indices count from the end of the array
        return value < 0 ? count + value : value - 1;
    }

    private static float clamp(float value) {
        // Bedrock rejects geometry outside its error bounds, see MIN_EXTENT; the mesh-wide scale
        // keeps the bounds inside them, so this only catches float rounding
        return Math.max(MIN_EXTENT, Math.min(MAX_EXTENT, value));
    }

    private static final class Mesh {
        private final List<Vector3Float> vertices;
        private final List<Vector2Float> uvs;
        private final Map<String, List<Face>> groups;
        private @Nullable String mtlFile;

        private Mesh(List<Vector3Float> vertices, List<Vector2Float> uvs, Map<String, List<Face>> groups, @Nullable String mtlFile) {
            this.vertices = vertices;
            this.uvs = uvs;
            this.groups = groups;
            this.mtlFile = mtlFile;
        }
    }

    /**
     * A face of a mesh: the vertex and texture coordinate indices of each of its corners. The
     * indices reference the mesh's own arrays, which the face carries a reference to.
     */
    private static final class Face {
        private final List<int[]> vertices;
        private final Mesh mesh;

        private Face(List<int[]> vertices, Mesh mesh) {
            this.vertices = vertices;
            this.mesh = mesh;
        }
    }
}