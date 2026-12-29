package net.openvoxel.engine.crafting;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class Recipe {

    public static final class Ingredient {
        public final String item;
        public final int count;

        public Ingredient(String item, int count) {
            this.item = item;
            this.count = Math.max(1, count);
        }
    }

    public final String id;
    public final String name;
    public final String station;
    public final float seconds;
    public final List<Ingredient> inputs;
    public final String outputItem;
    public final int outputCount;

    public Recipe(String id, String name, String station, float seconds,
                  List<Ingredient> inputs, String outputItem, int outputCount) {
        this.id = id;
        this.name = name;
        this.station = station == null || station.isEmpty() ? "workbench" : station;
        this.seconds = Math.max(0f, seconds);
        this.inputs = Collections.unmodifiableList(new ArrayList<>(inputs));
        this.outputItem = outputItem;
        this.outputCount = Math.max(1, outputCount);
    }

    public String needsText() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < inputs.size(); i++) {
            if (i > 0) sb.append(" + ");
            sb.append(inputs.get(i).count).append("x ").append(pretty(inputs.get(i).item));
        }
        return sb.toString();
    }

    public static String pretty(String material) {
        String raw = material;
        int c = raw.indexOf(':');
        if (c >= 0) raw = raw.substring(c + 1);
        StringBuilder sb = new StringBuilder();
        for (String w : raw.split("_")) {
            if (w.isEmpty()) continue;
            if (sb.length() > 0) sb.append(' ');
            sb.append(Character.toUpperCase(w.charAt(0))).append(w.substring(1));
        }
        return sb.toString();
    }
}
