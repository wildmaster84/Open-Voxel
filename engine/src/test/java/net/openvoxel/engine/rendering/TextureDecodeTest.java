package net.openvoxel.engine.rendering;

import net.openvoxel.engine.world.block.BlockType;

/**
 * Runs every registered block texture through the exact decode path used at
 * world join (BlockType.reloadTextures -> Texture.reload -> decode). GL is
 * never touched (decode is pixel-only), so this reproduces native stb
 * crashes/heap corruption headlessly. Run with
 * -Dorg.lwjgl.util.DebugAllocator=true to pinpoint invalid frees.
 */
public class TextureDecodeTest {

    public static void main(String[] args) {
        for (BlockType b : BlockType.values()) {
            b.forEachTexture(t -> {
                t.reload();
                System.out.println("[decode-ok] " + b);
            });
        }
        System.out.println("ALL TEXTURES DECODED");
    }
}
