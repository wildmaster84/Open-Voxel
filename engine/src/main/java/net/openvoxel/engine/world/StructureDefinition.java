package net.openvoxel.engine.world;

import net.openvoxel.engine.util.Json;
import net.openvoxel.engine.world.block.BlockState;
import net.openvoxel.engine.world.block.BlockRegistry;
import java.util.List;
import java.util.Map;


public final class StructureDefinition {

    public static final class Block {
        public final int dx, dy, dz;
        public final long state;
        public final boolean replaceAlways;
        public final boolean hasFacing;

        Block(int dx, int dy, int dz, long state, boolean replaceAlways, boolean hasFacing) {
            this.dx = dx; this.dy = dy; this.dz = dz;
            this.state = state;
            this.replaceAlways = replaceAlways;
            this.hasFacing = hasFacing;
        }
    }

    public final String name;
    public final String group;
    public final boolean rotate;
    public final boolean onlyReplaceAir;

    public final double chance;
    public final double forestChance;
    public final java.util.Set<Integer> ground;
    public final int minY, maxY;
    public final double minTemp, maxTemp;
    public final double minHumidity, maxHumidity;

    public final Block[] blocks;
    public final int radius;

    public static StructureDefinition load(String fileName, String jsonText) {
        Map<String, Object> root;
        try {
            root = Json.obj(Json.parse(jsonText));
        } catch (Json.JsonException e) {
            throw new IllegalArgumentException(fileName + ": " + e.getMessage(), e);
        }
        if (root == null) throw new IllegalArgumentException(fileName + ": root is not an object");

        String name = str(root, "name", fileName.replaceFirst("\\.json$", ""));
        String group = str(root, "group", name);
        boolean rotate = Json.bool(root.get("rotate"), false);
        boolean onlyReplaceAir = Json.bool(root.get("onlyReplaceAir"), true);

        Map<String, Object> wg = Json.obj(root.get("worldgen"));
        if (wg == null) throw new IllegalArgumentException(fileName + ": missing \"worldgen\" rules");
        double chance = Json.num(wg.get("chance"), 0);
        double forestChance = wg.containsKey("forestChance") ? Json.num(wg.get("forestChance"), 0) : -1;
        int minY = (int) Json.num(wg.get("minY"), 1);
        int maxY = (int) Json.num(wg.get("maxY"), Chunk.HEIGHT - 1);
        double minTemp = Json.num(wg.get("minTemp"), -2);
        double maxTemp = Json.num(wg.get("maxTemp"), 2);
        double minHumidity = Json.num(wg.get("minHumidity"), -2);
        double maxHumidity = Json.num(wg.get("maxHumidity"), 2);
        java.util.Set<Integer> ground = new java.util.HashSet<>();
        List<Object> g = Json.arr(wg.get("ground"));
        if (g != null) {
            for (Object o : g) {
                net.openvoxel.engine.world.block.Block t = byName(String.valueOf(o));
                if (t == null) throw new IllegalArgumentException(fileName + ": unknown ground block '" + o + "'");
                ground.add(t.getId());
            }
        }

        List<Object> arr = Json.arr(root.get("blocks"));
        if (arr == null || arr.isEmpty())
            throw new IllegalArgumentException(fileName + ": \"blocks\" must be a non-empty array");
        Block[] blocks = new Block[arr.size()];
        int radius = 0;
        for (int i = 0; i < arr.size(); i++) {
            Map<String, Object> b = Json.obj(arr.get(i));
            if (b == null) throw new IllegalArgumentException(fileName + ": block #" + i + " is not an object");
            List<Object> pos = Json.arr(b.get("pos"));
            if (pos == null || pos.size() != 3)
                throw new IllegalArgumentException(fileName + ": block #" + i + " needs pos [x,y,z]");
            int dx = ((Number) pos.get(0)).intValue();
            int dy = ((Number) pos.get(1)).intValue();
            int dz = ((Number) pos.get(2)).intValue();
            String blockName = String.valueOf(b.get("block"));
            Map<String, Object> props = Json.obj(b.get("properties"));
            long state = buildState(fileName, blockName, props);
            boolean replaceAlways = !onlyReplaceAir
                    || "always".equalsIgnoreCase(String.valueOf(b.getOrDefault("replace", "")));
            boolean hasFacing = props != null && props.containsKey("facing");
            blocks[i] = new Block(dx, dy, dz, state, replaceAlways, hasFacing);
            radius = Math.max(radius, Math.max(Math.abs(dx), Math.abs(dz)));
        }

        return new StructureDefinition(name, group, rotate, onlyReplaceAir,
                chance, forestChance, ground, minY, maxY, minTemp, maxTemp,
                minHumidity, maxHumidity, blocks, radius);
    }

    private StructureDefinition(String name, String group, boolean rotate, boolean onlyReplaceAir,
                                double chance, double forestChance, java.util.Set<Integer> ground,
                                int minY, int maxY, double minTemp, double maxTemp,
                                double minHumidity, double maxHumidity,
                                Block[] blocks, int radius) {
        this.name = name; this.group = group;
        this.rotate = rotate; this.onlyReplaceAir = onlyReplaceAir;
        this.chance = chance; this.forestChance = forestChance;
        this.ground = ground;
        this.minY = minY; this.maxY = maxY;
        this.minTemp = minTemp; this.maxTemp = maxTemp;
        this.minHumidity = minHumidity; this.maxHumidity = maxHumidity;
        this.blocks = blocks; this.radius = radius;
    }

    static int[] rotOffset(int x, int z) { return new int[]{-z, x}; }

    private static int rotFacing(int f) {
        switch (f) {
            case BlockState.FACING_NORTH: return BlockState.FACING_EAST;
            case BlockState.FACING_EAST:  return BlockState.FACING_SOUTH;
            case BlockState.FACING_SOUTH: return BlockState.FACING_WEST;
            default:                      return BlockState.FACING_NORTH;
        }
    }

    private static int rotVerticalSlab(int kind) {
        switch (kind) {
            case BlockState.SLAB_KIND_VERTICAL_NORTH: return BlockState.SLAB_KIND_VERTICAL_EAST;
            case BlockState.SLAB_KIND_VERTICAL_EAST:  return BlockState.SLAB_KIND_VERTICAL_SOUTH;
            case BlockState.SLAB_KIND_VERTICAL_SOUTH: return BlockState.SLAB_KIND_VERTICAL_WEST;
            default:                                  return BlockState.SLAB_KIND_VERTICAL_NORTH;
        }
    }

    long rotateState(Block b, int k) {
        long s = b.state;
        for (int i = 0; i < k; i++) {
            if (b.hasFacing) s = BlockState.withFacing(s, rotFacing(BlockState.facing(s)));
            int axis = BlockState.logAxis(s);
            if (axis == BlockState.AXIS_X) s = BlockState.withAxis(s, BlockState.AXIS_Z);
            else if (axis == BlockState.AXIS_Z) s = BlockState.withAxis(s, BlockState.AXIS_X);
            int slab = BlockState.slabKind(s);
            if (slab >= BlockState.SLAB_KIND_VERTICAL_NORTH) s = BlockState.asSlab(s, rotVerticalSlab(slab));
        }
        return s;
    }

    static int[] rotOffset(int dx, int dz, int k) {
        int x = dx, z = dz;
        for (int i = 0; i < k; i++) { int t = x; x = -z; z = t; }
        return new int[]{x, z};
    }

    private static long buildState(String fileName, String blockName, Map<String, Object> props) {
        net.openvoxel.engine.world.block.Block type = byName(blockName);
        if (type == null)
            throw new IllegalArgumentException(fileName + ": unknown block '" + blockName + "'");
        long s = BlockState.make(type.getId());
        if (props == null) return s;

        int facing = -1;
        Object f = props.get("facing");
        if (f != null) {
            facing = parseFacing(String.valueOf(f));
            if (facing < 0) throw new IllegalArgumentException(fileName + ": bad facing '" + f + "'");
        }
        boolean upside = false;
        Object half = props.get("half");
        if (half != null) upside = "top".equalsIgnoreCase(String.valueOf(half));
        if (facing >= 0 || half != null)
            s = BlockState.asDirectional(s, Math.max(facing, 0), upside);

        Object slab = props.get("slab");
        if (slab != null) {
            int kind = parseSlabKind(String.valueOf(slab));
            if (kind < 0) throw new IllegalArgumentException(fileName + ": bad slab kind '" + slab + "'");
            s = BlockState.asSlab(s, kind);
        }
        Object axis = props.get("axis");
        if (axis != null) {
            switch (String.valueOf(axis).toLowerCase()) {
                case "x": s = BlockState.withAxis(s, BlockState.AXIS_X); break;
                case "y": s = BlockState.withAxis(s, BlockState.AXIS_Y); break;
                case "z": s = BlockState.withAxis(s, BlockState.AXIS_Z); break;
                default: throw new IllegalArgumentException(fileName + ": bad axis '" + axis + "'");
            }
        }
        if (props.containsKey("open") || props.containsKey("hinge")) {
            boolean open = Json.bool(props.get("open"), false);
            boolean hingeRight = "right".equalsIgnoreCase(String.valueOf(props.getOrDefault("hinge", "left")));
            s = BlockState.asDoor(s, facing >= 0 ? facing : BlockState.facing(s), open, hingeRight);
        }
        if (props.containsKey("level") || props.containsKey("falling")) {
            int level = props.containsKey("level") ? ((Number) props.get("level")).intValue() : 0;
            s = BlockState.asWater(s, level, Json.bool(props.get("falling"), false));
        }
        return s;
    }

    private static int parseFacing(String f) {
        switch (f.toLowerCase()) {
            case "north": return BlockState.FACING_NORTH;
            case "south": return BlockState.FACING_SOUTH;
            case "east":  return BlockState.FACING_EAST;
            case "west":  return BlockState.FACING_WEST;
            default: return -1;
        }
    }

    private static int parseSlabKind(String k) {
        switch (k.toLowerCase()) {
            case "bottom":          return BlockState.SLAB_KIND_BOTTOM;
            case "top":             return BlockState.SLAB_KIND_TOP;
            case "double":          return BlockState.SLAB_KIND_DOUBLE;
            case "vertical_north":  return BlockState.SLAB_KIND_VERTICAL_NORTH;
            case "vertical_south":  return BlockState.SLAB_KIND_VERTICAL_SOUTH;
            case "vertical_east":   return BlockState.SLAB_KIND_VERTICAL_EAST;
            case "vertical_west":   return BlockState.SLAB_KIND_VERTICAL_WEST;
            default: return -1;
        }
    }

    private static net.openvoxel.engine.world.block.Block byName(String name) {
        for (net.openvoxel.engine.world.block.Block t : BlockRegistry.all())
            if (t.getName().equalsIgnoreCase(name)) return t;
        return null;
    }

    private static String str(Map<String, Object> m, String key, String def) {
        Object v = m.get(key);
        return v != null ? String.valueOf(v) : def;
    }
}
