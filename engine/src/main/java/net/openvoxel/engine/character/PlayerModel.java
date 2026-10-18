package net.openvoxel.engine.character;

/**
 * The built-in debug player model ("Steve-shaped" scaffolding — every part
 * is labeled on the debug skin). Same geometry the renderer has shipped
 * with, now expressed through the shared ModelBuilder so custom .bbmodel
 * imports take the identical path.
 *
 * Units: 16 = 1 block. Model is 32u (2 blocks) tall, feet at y=0, front -z.
 * UV layout: classic 64x64 box-UV template at 2x on a 128x128 texture
 * (px offsets below are already x2: torso (32,32) = template (16,16), ...).
 */
public final class PlayerModel {

    public static ModelData createDefault() {
        ModelBuilder b = new ModelBuilder(128, 128, 2f);

        b.beginPart("head", 0f, 24f / 16f, 0f);          // neck
        b.box(-4, 24, -4, 4, 32, 4, 0, 0);

        b.beginPart("torso", 0f, 12f / 16f, 0f);         // waist
        b.box(-4, 12, -2, 4, 24, 2, 32, 32);

        b.beginPart("arm_l", 6f / 16f, 23f / 16f, 0f);   // shoulder
        b.box(4, 12, -2, 8, 24, 2, 80, 32);

        b.beginPart("arm_r", -6f / 16f, 23f / 16f, 0f);
        b.box(-8, 12, -2, -4, 24, 2, 64, 96);

        b.beginPart("leg_l", 2f / 16f, 12f / 16f, 0f);   // hip
        b.box(0, 0, -2, 4, 12, 2, 0, 32);

        b.beginPart("leg_r", -2f / 16f, 12f / 16f, 0f);
        b.box(-4, 0, -2, 0, 12, 2, 32, 96);

        return b.build();
    }

    private PlayerModel() {}
}
