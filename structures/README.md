# Custom Structures

Worldgen structures are JSON files in this folder. The generator loads every
`*.json` here at startup (restart or `StructureRegistry.reload()` to pick up
changes). If this folder is missing or empty, the legacy hardcoded oak is
used instead.

The game looks for `structures/` in the working directory — that means this
folder next to the client when playing singleplayer, and a copy next to the
server jar for a dedicated server. Override with `-Dopenvoxel.structures=<path>`.

## File format

```json
{
  "name": "my_hut",
  "group": "village",
  "rotate": true,
  "onlyReplaceAir": true,
  "worldgen": {
    "chance": 0.002,
    "forestChance": 0.01,
    "ground": ["grass", "snowy_grass"],
    "minY": 96,
    "maxY": 180,
    "minTemp": -0.25,
    "maxTemp": 1.0
  },
  "blocks": [
    {"pos": [0, 0, 0], "block": "oak_log", "replace": "always"},
    {"pos": [0, 1, 0], "block": "stair", "properties": {"facing": "north"}},
    {"pos": [1, 0, 0], "block": "slab",  "properties": {"slab": "top"}}
  ]
}
```

- **`pos`** — offset from the anchor. The anchor sits at the first air cell
  above the ground, so `[0, 0, 0]` is ground level and y grows upward.
- **`block`** — block type name, case-insensitive (`oak_log`, `stone`, ...).
- **`replace`** — `"always"` overwrites anything (foundations, trunks);
  omitted = only into air (unless `onlyReplaceAir: false`).
- **Blocks are written in JSON order** — list `replace: "always"` blocks
  first so later air-only blocks yield to them.

## Groups and variants

Files sharing a `group` name share ONE spawn roll per column; a random
member is picked. This is how the default oaks vary trunk height
(`oak_tree_4/5/6.json` are all group `oak_tree`). It's also the foundation
for procedural villages: make each building piece its own file in one group
and the generator scatters random pieces. (Coherent village layouts with
roads/plots are a separate future system.)

## Rotation

`"rotate": true` rotates the piece a random 90° multiple per spawn. Offsets
rotate around the anchor; blocks whose JSON declares `facing` get their
facing rotated too, log `axis` swaps x/z, and vertical slabs follow. Blocks
without a declared `facing` are never given one.

## Spawn rules (`worldgen`)

- `chance` — per-column probability (0.012 ≈ a tree every ~83 columns).
- `forestChance` — optional; used instead of `chance` inside forest-noise
  areas (density > 0.15).
- `ground` — surface block names the piece may root on. Omit to skip check.
- `minY` / `maxY` — anchor height bounds (sea level is 92).
- `minTemp` / `maxTemp` — climate bounds in [-1, 1]; snow is below -0.25.

## Properties

`facing`: north/south/east/west · `half`: top/bottom ·
`slab`: bottom/top/double/vertical_north/south/east/west ·
`axis`: x/y/z (logs) · `open`, `upper`: bool (doors) ·
`hinge`: left/right · `level`: 0-7, `falling`: bool (liquids)

## BlockBench plugin

`tools/blockbench/openvoxel_structures.js` — install via BlockBench →
File → Plugins → "Load Plugin from File". Adds **Import/Export OpenVoxel
Structure** to the File menu.

- Work in a **Generic Model** project; 1 block = 16 units, origin = anchor
  (ground level), axes match the game (+X east, +Y up, +Z south).
- A cube spanning several grid cells becomes several blocks — build walls
  as single boxes.
- Cube name = block name. Properties inline: `stair[facing=north;half=top]`.
  Prefix `!` for replace-always: `!oak_log`.
- Export pops a dialog for the worldgen rules (chance, group, ground, ...);
  they're remembered for re-export and restored on import.
