# Open-Voxel Texture Guidelines

Rules and reference for anyone making block textures for Open-Voxel.
The goal: a coherent original look that is **deliberately not Minecraft**.
If a texture would be indistinguishable from Minecraft's in a side-by-side
screenshot, it is not done.

---

## 1. Why these rules exist

Minecraft's textures are copyrighted Mojang assets, and its *style* is
instantly recognizable. Open-Voxel ships only original art. These rules
exist so that:

1. Everything is legally clean — no Mojang assets, no edits of them, no
   "faithful" or community-pack derivatives.
2. The game reads as itself in a screenshot, not as a Minecraft clone.

**Banned sources:** Minecraft's own textures (any version), Minecraft
resource packs (Faithful, etc.), AI generations trained to mimic Minecraft,
and "heavily referenced" copies of any of these. Starting from a Minecraft
texture and editing it does not make it original — start from a blank
canvas.

---

## 2. Technical specification

| Property | Requirement |
|---|---|
| Format | PNG (RGB or RGBA) |
| Size | **16×16 px** per tile (1 texel = 1/16 block) |
| Location | `engine/src/main/resources/textures/blocks/` |
| Naming | `snake_case.png`, matching the path in `BlockType` |
| Faces | Separate files per face, suffix convention: `_top`, `_side`, `_bottom` |
| Alpha | Solid blocks: hard cutout only — 0 or 255. **Liquids are the exception:** water carries its translucency in the PNG (~185–240 alpha per texel) |

**Animations** (water, lava, fire-style blocks): stack frames vertically in
one tall PNG (16 wide, 16×N tall) and register the texture with the
animation flag in `BlockType` — see §6. The engine plays the strip at a
fixed frame time; there is **no metadata file** (`.mcmeta` is not read by
the engine — the ones currently in the folder are Minecraft leftovers and
get deleted with the rest of the placeholder set). **Liquids use 16-frame
strips** (16×256) with 1 texel/frame drift so frame 16 wraps seamlessly
into frame 0; still and flowing variants are separate files
(`water_still.png` horizontal drift, `water_flow.png` diagonal drift).

**Lighting is the engine's job.** Open-Voxel applies per-face directional
shading and skylight at render time. Textures must be **flat-lit**:

- NO baked top-light gradients
- NO baked ambient occlusion in corners/edges
- NO baked highlights or drop shadows

A texture with baked lighting will double-shade in game and look wrong.

**Tiling:** textures tile across large planes. No visible seams, no
strong one-texel-wide features at tile borders, no large shapes that make
an obvious repeating "stamp" pattern at distance.

---

## 3. The Open-Voxel look

Three pillars. Every texture is judged against them.

### 3.1 Clean over noisy

Minecraft's signature is busy high-contrast per-pixel noise. Open-Voxel
goes for **calm base + deliberate detail**:

- Base = **fine LOW-contrast grain** (adjacent tones ≤ ~5 lightness apart).
  Flat single-color regions read as plastic; grain is what makes pixel art
  read as material. What is banned is *high-contrast* 1-texel noise.
- Details are **shaped stamps with an identity** — a blade, a pebble, a
  chisel facet — never raw noise cells. Each detail gets 2–4 texels and a
  deliberate silhouette.
- Details are **evenly distributed** (jittered grid, not pure random
  scatter): no clumps, no empty dead zones.
- **70/30 rule:** roughly 70% of texels sit in the 2–3 base tones, 30% in
  detail tones. If detail crowds out the base, the texture will read busy.
- A texture should survive the squint test: at half-size you should still
  see its structure, not gray mush

### 3.2 Our palette, not theirs

Use the shared palette anchors below. Do not eyedrop Minecraft screenshots
or packs. Base tones deliberately sit *away* from Minecraft's:

| Material | Minecraft leans | Open-Voxel leans |
|---|---|---|
| Grass green | warm yellow-green | cooler, deeper green |
| Dirt | yellow-brown | red-brown / umber |
| Stone | neutral-warm gray | cooler blue-gray |
| Wood bark | orange-brown | grayed brown, desaturated |
| Planks | bright tan | muted, cooler tan |
| Sand | pale yellow | warm off-white / ivory |

- Per texture: **4–8 colors** is the norm, ~12 maximum
- Hue-shift your ramps (shadows shift cooler/purple, highlights shift
  warmer/lighter) — never ramp by just adding black or white
- Saturation discipline: natural terrain blocks stay mid-saturation.
  High saturation is reserved for things that must pop (ores, flowers,
  special blocks)

### 3.3 Own the silhouettes

Minecraft motifs are banned even in original colors. Do not reproduce:

- **Planks:** MC's 4 horizontal boards. Ours use a different board count,
  direction, or join pattern.
- **Logs:** MC's bark-ring cross-section. Design our own end-grain.
- **Ores:** MC's scattered rounded blobs. Ours use angular crystal/shard
  clusters — ore should be identifiable by *shape family*, not just color.
- **Grass side:** MC's specific dirt-with-green-lip edge shape.
- **Cobble:** MC's rounded-stone cell pattern.
- Any face, mob, item icon, or UI motif from Minecraft (creeper face, etc.)

---

## 4. Craft rules (apply to every texture)

1. **No banding.** Long unbroken ramps of evenly-spaced colors read as
   cheap. Break gradients with texture.
2. **No pillow shading.** Shading that radiates evenly from the center is
   banned — remember, the engine lights the block; the texture only
   carries *material* detail.
3. **Contrast between neighbors.** An ore must be distinguishable from
   bare stone at 15 blocks away. Test pairs that appear together, not
   singles in isolation.
4. **Value check.** Convert to grayscale: the texture should still show
   clear shapes. If it turns to flat gray, the value range is too narrow.
5. **Border discipline.** On full cubes, nothing important should sit in
   the outer 1-texel ring — adjacent faces meet there and features get
   visually clipped.
6. **Consistent texel scale.** All blocks share the 16px grid. Don't draw
   sub-texel detail that only renders as noise.

---

## 5. Workflow

### Priority order for replacement

Highest-visibility first (these dominate every screenshot):

1. `grass_top`, `grass_side`, `dirt`
2. `stone`, `bedrock`
3. `sand`, `water_still` (animated)
4. Logs and leaves (all wood types)
5. Planks (all wood types)
6. Ores and mineral blocks
7. Everything else (plants, doors, utility blocks)

### Review checklist (artist self-check before submitting)

- [ ] 16×16 PNG, correct name and folder
- [ ] Flat-lit: no baked gradients, AO, or highlights
- [ ] 4–12 colors, hue-shifted ramps
- [ ] Squint test passed (shapes read at half size)
- [ ] Tiles invisibly: checked on a 5×5×1 wall
- [ ] Distance test: reads correctly at 2, 10, and 30 blocks
- [ ] Neighbor test: checked against the blocks it touches in worldgen
- [ ] Side-by-side test: next to Minecraft's equivalent, the two are
      obviously different at a glance
- [ ] Original work: blank-canvas start, no traced or edited sources

### Submission

- PNG files, exact engine filenames, in a folder per batch
- Include a screenshot of the texture on a test wall in-game when possible
- Note any palette colors you had to invent outside the anchor table —
  they'll be folded back into the palette

---

## 6. Adding a new block (for developers)

Textures are wired in `BlockType.java`:

```java
// single texture, all faces
MY_BLOCK(nextId, texture("textures/blocks/my_block.png"), BlockShape.CUBE)

// top / bottom / side
MY_BLOCK(nextId, texture(".../my_top.png"), texture(".../my_bottom.png"),
         texture(".../my_side.png"), BlockShape.CUBE)

// animated (vertical frame strip)
MY_BLOCK(nextId, texture(".../my_animated.png", true), BlockShape.CUBE)
```

The file must exist at build time — missing textures fail fast, so a
renamed or dropped file will not silently ship.
