package org.geysermc.hydraulic.pack.converter;

import net.kyori.adventure.key.Key;
import org.geysermc.hydraulic.block.DefaultUvs;
import org.geysermc.hydraulic.util.GeometryNaming;
import org.geysermc.pack.converter.pipeline.AssetExtractor;
import org.geysermc.pack.converter.pipeline.ExtractionContext;
import org.geysermc.pack.converter.type.model.ModelStitcher;
import team.unnamed.creative.ResourcePack;
import team.unnamed.creative.model.Model;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;

public class CustomModelConverter implements AssetExtractor<Model> {
    private final ModelStitcher.Provider modelProvider;

    public CustomModelConverter(ModelStitcher.Provider modelProvider) {
        this.modelProvider = modelProvider;
    }

    @Override
    public Collection<Model> extract(ResourcePack pack, ExtractionContext context) {
        // The converter names a geometry after the model key's last path segment, so models that
        // reuse a segment across nested folders, EG block/foo/block and block/bar/block, would all
        // write to one geometry and the rest would be dropped. Work out which segments are shared
        // so each colliding model can be given a unique name before it is converted.
        Set<String> sharedSegments = GeometryNaming.sharedSegments(pack.models().stream().map(Model::key).toList());

        List<Model> models = new ArrayList<>(pack.models().size());
        for (Model model : pack.models()) {
            // Resolve the base model through the provider, which reads the mod's packs the
            // pre-processors mutated: a model rebuilt from part models replaces the element-less
            // model the mod ships, and stitching that disk-loaded element-less model would write
            // no geometry for the block. Models the provider doesn't know keep the loaded model
            Model baseModel = this.modelProvider.model(model.key());
            if (baseModel == null) {
                baseModel = model;
            }

            Model stitched = new ModelStitcher(this.modelProvider, baseModel, context.logListener()).stitch();
            if (stitched == null) {
                continue;
            }

            // Rename a model whose last segment is shared so its geometry gets a unique name,
            // see GeometryNaming. The stitched model carries its own textures and elements, so
            // changing the key only changes the geometry name the converter derives from it.
            Key key = stitched.key();
            String segment = GeometryNaming.geometrySegment(key, sharedSegments);
            String leaf = key.value().substring(key.value().lastIndexOf('/') + 1);
            if (!segment.equals(leaf)) {
                stitched = stitched.toBuilder()
                        .key(Key.key(key.namespace(), rebuildValue(key.value(), segment)))
                        .build();
            }

            models.add(DefaultUvs.fill(stitched)); // Fill in UVs that are missing and Java would default
        }

        return models;
    }

    /**
     * Rebuilds a model key's value with its last segment replaced, keeping the folder path the
     * geometry name was worked out from, EG {@code block/foo/block} with segment {@code foo_block}
     * becomes {@code block/foo_block}.
     */
    private static String rebuildValue(String value, String segment) {
        int slash = value.lastIndexOf('/');
        return slash == -1 ? segment : value.substring(0, slash + 1) + segment;
    }
}