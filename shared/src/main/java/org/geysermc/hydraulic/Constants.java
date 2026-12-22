package org.geysermc.hydraulic;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.Strictness;

public class Constants {
    public static final String MOD_ID = "hydraulic";
    public static final String MOD_NAME = "Hydraulic";
    public static final String VERSION = "1.0.0-SNAPSHOT";

    public static final Gson GSON = new GsonBuilder()
            .setStrictness(Strictness.LENIENT)
            .setPrettyPrinting()
            .create();

    public static final String BEDROCK_TEXTURE_LOCATION = "textures/%s.png";

    /**
     * Bedrock clients fail to read resource pack files whose path reaches 80 characters, so the
     * pack writers shorten texture paths that long. Shortened paths are hashed, which keeps them
     * collision-free, and the hash replaces the whole path, which keeps the result deterministic:
     * the same Java texture location always shortens to the same Bedrock path, no matter which mod
     * writes it, so a mod that references another mod's texture resolves to the same shortened path.
     */
    public static final int BEDROCK_MAX_TEXTURE_PATH_LENGTH = 79;
}
