package net.openvoxel.engine.net.packet;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import net.openvoxel.engine.crafting.Recipe;
import net.openvoxel.engine.net.Protocol;

public final class RecipeSyncPacket extends Packet {

    public final List<Recipe> recipes = new ArrayList<>();

    @Override public int id() { return Protocol.RECIPE_SYNC; }

    @Override public void write(Protocol.PayloadWriter w) throws IOException {
        w.u16(recipes.size());
        for (Recipe r : recipes) {
            w.utf(r.id).utf(r.name).utf(r.station).f32(r.seconds);
            w.u8(r.inputs.size());
            for (Recipe.Ingredient in : r.inputs) {
                w.utf(in.item).u16(in.count);
            }
            w.utf(r.outputItem).u16(r.outputCount);
        }
    }

    @Override public void read(Protocol.PayloadReader r) throws IOException {
        int n = r.u16();
        for (int i = 0; i < n; i++) {
            String id = r.utf();
            String name = r.utf();
            String station = r.utf();
            float seconds = r.f32();
            int ic = r.u8();
            List<Recipe.Ingredient> inputs = new ArrayList<>(ic);
            for (int j = 0; j < ic; j++) {
                inputs.add(new Recipe.Ingredient(r.utf(), r.u16()));
            }
            String out = r.utf();
            int outCount = r.u16();
            recipes.add(new Recipe(id, name, station, seconds, inputs, out, outCount));
        }
    }
}
