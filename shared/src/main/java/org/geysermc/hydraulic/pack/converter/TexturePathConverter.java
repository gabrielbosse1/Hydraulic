package org.geysermc.hydraulic.pack.converter;

import org.geysermc.hydraulic.util.PackUtil;
import org.geysermc.pack.bedrock.resource.BedrockResourcePack;
import org.geysermc.pack.converter.pipeline.AssetCombiner;
import org.geysermc.pack.converter.pipeline.AssetConverter;
import org.geysermc.pack.converter.pipeline.AssetExtractor;
import org.geysermc.pack.converter.pipeline.CombineContext;
import org.geysermc.pack.converter.pipeline.ConversionContext;
import org.geysermc.pack.converter.pipeline.ExtractionContext;
import org.geysermc.pack.converter.type.texture.TextureConverter;
import org.geysermc.pack.converter.type.texture.transformer.TransformedTexture;
import org.jetbrains.annotations.NotNull;
import team.unnamed.creative.ResourcePack;
import team.unnamed.creative.texture.Texture;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * Wraps the converter's texture pipeline to shorten output paths Bedrock clients can't read, EG
 * textures from mods with deeply nested texture folders. The converter inserts the mod id into
 * each output path when it writes the files, so the shortening has to happen here, once the full
 * path is known; the terrain atlas and item atlas entries the pack modules register hash the same
 * full path, so they keep pointing at the shortened files.
 */
public class TexturePathConverter implements AssetExtractor<Texture>, AssetConverter<Texture, TransformedTexture>, AssetCombiner<TransformedTexture> {
    private final TextureConverter delegate = TextureConverter.INSTANCE;

    @Override
    public Collection<Texture> extract(@NotNull ResourcePack pack, @NotNull ExtractionContext context) {
        return delegate.extract(pack, context);
    }

    @Override
    public TransformedTexture convert(@NotNull Texture texture, @NotNull ConversionContext context) throws Exception {
        return delegate.convert(texture, context);
    }

    @Override
    public void include(@NotNull BedrockResourcePack pack, @NotNull List<TransformedTexture> textures, @NotNull CombineContext context) {
        String modId = context.textureSubDirectory();
        if (modId != null) {
            for (TransformedTexture texture : textures) {
                List<String> outputs = texture.output();
                if (outputs == null || outputs.isEmpty()) {
                    continue;
                }

                List<String> shortened = new ArrayList<>(outputs.size());
                for (String output : outputs) {
                    shortened.add(shortenOutput(output, modId));
                }

                texture.output(shortened);
            }
        }

        delegate.include(pack, textures, context);
    }

    /**
     * Shortens one converter output path if the file it becomes would be too long. The converter
     * writes each output as {@code textures/<firstSegment>/<modId>/<remainder>}, so the full path
     * is rebuilt here and hashed with {@link PackUtil#shortenTexturePath}; the output is then
     * rewritten to keep only its first segment and the hash, which the converter formats back into
     * the same shortened full path.
     *
     * @param output the converter output path, with extension
     * @param modId the mod id the converter inserts into the path
     * @return the output path, shortened if the full path was too long
     */
    @NotNull
    private static String shortenOutput(@NotNull String output, @NotNull String modId) {
        int split = output.indexOf('/');
        if (split < 0) {
            return output;
        }

        String firstSegment = output.substring(0, split);
        String full = "textures/" + firstSegment + "/" + modId + "/" + output.substring(split + 1);
        String shortened = PackUtil.shortenTexturePath(full);
        if (shortened.equals(full)) {
            return output;
        }

        // The hash replaced everything below the mod folder, so keep the first segment and the hash
        String fileName = shortened.substring(shortened.lastIndexOf('/') + 1);
        return firstSegment + "/" + fileName;
    }
}