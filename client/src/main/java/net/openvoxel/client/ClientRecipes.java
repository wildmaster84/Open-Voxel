package net.openvoxel.client;

import net.openvoxel.engine.crafting.Recipe;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class ClientRecipes {

    public interface CraftListener {
        void onCraftResult(String recipeId, boolean ok, String message);
    }

    private static volatile List<Recipe> all = Collections.emptyList();
    private static volatile CraftListener listener;

    private ClientRecipes() {}

    public static void applySync(List<Recipe> recipes) {
        all = Collections.unmodifiableList(new ArrayList<>(recipes));
    }

    public static List<Recipe> all() {
        return all;
    }

    public static List<Recipe> forStation(String station) {
        List<Recipe> out = new ArrayList<>();
        for (Recipe r : all) {
            if (r.station.equals(station)) out.add(r);
        }
        return out;
    }

    public static Recipe byId(String id) {
        for (Recipe r : all) {
            if (r.id.equals(id)) return r;
        }
        return null;
    }

    public static void setCraftListener(CraftListener l) {
        listener = l;
    }

    public static void fireCraftResult(String recipeId, boolean ok, String message) {
        CraftListener l = listener;
        if (l != null) l.onCraftResult(recipeId, ok, message);
    }

    public static void reset() {
        all = Collections.emptyList();
        listener = null;
    }
}
