package net.openvoxel.engine.item;

import net.openvoxel.engine.nbt.NbtCompound;
import net.openvoxel.engine.nbt.NbtList;

import java.util.List;
import java.util.Set;

/**
 * A counted stack of a Material plus arbitrary NBT data — display name,
 * lore lines, color, canPlaceIn restriction, and any custom keys a game
 * feature hangs on it. Empty inventory slots are plain null, never
 * zero-count stacks.
 *
 * Well-known data keys (all optional):
 *   "name"       string        custom display name (else the material name)
 *   "lore"       list<string>  tooltip lines
 *   "color"      int           RGB tint
 *   "canPlaceIn" list<string>  container tags this stack is restricted to
 */
public final class ItemStack {
    private final Material material;
    private int count;
    private final NbtCompound data;

    public ItemStack(Material material, int count) {
        this(material, count, new NbtCompound());
    }

    public ItemStack(Material material, int count, NbtCompound data) {
        if (material == null) throw new IllegalArgumentException("stack needs a material");
        this.material = material;
        this.count = count;
        this.data = data != null ? data : new NbtCompound();
    }

    public Material material()  { return material; }
    public int count()          { return count; }
    public void setCount(int c) { count = c; }
    /** Mutable custom data — mutate then let the owner mark itself dirty. */
    public NbtCompound data()   { return data; }
    public int maxStack()       { return material.maxStack(); }

    // ---- well-known data ----

    public String displayName() {
        String n = data.getString("name");
        if (n != null) return n;
        // Fallback: prettify the registry id ("block:oak_log" -> "Oak Log").
        String raw = material.itemName();
        int colon = raw.indexOf(':');
        if (colon >= 0) raw = raw.substring(colon + 1);
        StringBuilder sb = new StringBuilder(raw.length());
        for (String w : raw.split("_")) {
            if (w.isEmpty()) continue;
            if (sb.length() > 0) sb.append(' ');
            sb.append(Character.toUpperCase(w.charAt(0)));
            if (w.length() > 1) sb.append(w.substring(1));
        }
        return sb.toString();
    }

    public List<String> lore() {
        NbtList l = data.getList("lore");
        return l != null ? l.asStrings() : List.of();
    }

    /** RGB tint, or def when unset. */
    public int color(int def) { return data.getInt("color", def); }

    /** Container tags this stack may go into, or null = unrestricted. */
    public List<String> canPlaceIn() {
        NbtList l = data.getList("canPlaceIn");
        return l != null ? l.asStrings() : null;
    }

    /**
     * The two-sided container filter: the container's accepted tags must
     * match one of the material's tags (empty/null container tags = accepts
     * everything), AND the stack's own canPlaceIn restriction (when set)
     * must name this container's tag.
     */
    public boolean fitsContainer(Set<String> containerAccepted, String containerTag) {
        if (containerAccepted != null && !containerAccepted.isEmpty()) {
            boolean tagMatch = false;
            for (String t : material.tags())
                if (containerAccepted.contains(t)) { tagMatch = true; break; }
            if (!tagMatch) return false;
        }
        if (containerTag != null) {
            List<String> cpi = canPlaceIn();
            if (cpi != null && !cpi.contains(containerTag)) return false;
        }
        return true;
    }

    /** Same material and identical custom data (name/lore/etc. must match). */
    public boolean isStackableWith(ItemStack o) {
        return o != null && o.material == material && data.contentEquals(o.data);
    }

    public ItemStack copy() {
        return new ItemStack(material, count, data.copy());
    }

    // ---- persistence / wire ----

    public NbtCompound toNbt() {
        return new NbtCompound()
                .putInt("id", material.id())
                .putInt("count", count)
                .putCompound("data", data.copy());
    }

    /** Null when the material id is unknown (item removed from the registry). */
    public static ItemStack fromNbt(NbtCompound nbt) {
        if (nbt == null) return null;
        Material m = Material.byId(nbt.getInt("id", -1));
        if (m == null) return null;
        NbtCompound d = nbt.getCompound("data");
        return new ItemStack(m, nbt.getInt("count", 1), d != null ? d.copy() : new NbtCompound());
    }
}
