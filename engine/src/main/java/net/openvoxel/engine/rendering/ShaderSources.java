package net.openvoxel.engine.rendering;

/**
 * The engine's GLSL 330 shader sources, as constants. Single source of
 * truth shared by the runtime (GL compiles the text directly; Vulkan's
 * VulkanShaders rewrites it to 450) and the build-time ShaderBake, which
 * precompiles SPIR-V so the client jar doesn't need lwjgl-shaderc (~11 MB
 * of natives). Keep every program here — anything created via
 * Gfx.createProgram outside this list will miss the bake and fall back to
 * runtime shaderc, which the shaded client jar excludes.
 *
 * <p>Style constraint: one in/out declaration per line — VulkanShaders'
 * location assigner parses line-wise (GL accepts multiple per line, SPIR-V
 * rewrite doesn't).
 */
public final class ShaderSources {
    private ShaderSources() {}

    // ---- chunk terrain (Renderer) ----
    public static final String CHUNK_VERT =
        "#version 330 core\n" +
        // Packed vertex format (16B/vertex, matches ChunkMesher):
        // pos = 3 normalized ushorts (x,z in [0,1] -> *16, y -> *512),
        // uv = 2 normalized ushorts, layer = 1 normalized ushort holding the
        // RAW layer index (*65535 recovers it), light = 4 normalized ubytes
        // (ao, skylight, blockLight, pad) already in 0..1.
        "layout(location = 0) in vec3 position;\n" +
        "layout(location = 1) in vec2 texCoord;\n" +
        "layout(location = 2) in float texLayer;\n" +
        "layout(location = 3) in vec4 lightPack;\n" +
        "out vec2 vTexCoord;\n" +
        "out float vLayer;\n" +
        "out float vAO;\n" +
        "out float vSkylight;\n" +
        "out float vBlockLight;\n" +
        "uniform mat4 projection;\n" +
        "uniform mat4 view;\n" +
        "uniform vec3 uChunkOffset;\n" +
        "void main() {\n" +
        "  vec3 localPos = vec3(position.x * 16.0, position.y * 512.0, position.z * 16.0);\n" +
        "  gl_Position = projection * view * vec4(localPos + uChunkOffset, 1.0);\n" +
        "  vTexCoord = texCoord;\n" +
        "  vLayer = texLayer * 65535.0;\n" +
        "  vAO = lightPack.x;\n" +
        "  vSkylight = lightPack.y;\n" +
        "  vBlockLight = lightPack.z;\n" +
        "}";
    public static final String CHUNK_FRAG =
        "#version 330 core\n" +
        "in vec2 vTexCoord;\n" +
        "in float vLayer;\n" +
        "in float vAO;\n" +
        "in float vSkylight;\n" +
        "in float vBlockLight;\n" +
        "out vec4 FragColor;\n" +
        "uniform sampler2DArray blockTexture;\n" +
        "uniform float uFrameOffset;\n" +
        "uniform float uDayFactor;\n" +
        "void main() {\n" +
        "  vec4 tex = texture(blockTexture, vec3(vTexCoord.xy, vLayer + uFrameOffset));\n" +
        "  if (tex.a <= 0.1) discard;\n" +
        "  float ao = clamp(vAO, 0.0, 1.0);\n" +
        // skylight is baked day-independent; day factor is applied here.
        "  float brightness = max(vSkylight * (0.2 + 0.8 * uDayFactor), vBlockLight) * ao;\n" +
        "  brightness = max(brightness, 0.12);\n" +
        "  FragColor = vec4(tex.rgb * brightness, tex.a);\n" +
        "}";

    // ---- sky (Renderer) ----
    public static final String SKY_VERT =
        "#version 330 core\n" +
        "layout(location=0) in vec3 aPos;\n" +
        "out vec3 vDir;\n" +
        "uniform mat4 projection;\n" +
        "uniform mat4 view;\n" +
        "void main(){\n" +
        "  vDir = aPos;\n" +
        "  mat4 viewNoTrans = mat4(mat3(view));\n" +
        "  vec4 pos = projection * viewNoTrans * vec4(aPos, 1.0);\n" +
        "  gl_Position = vec4(pos.xy, pos.w, pos.w);\n" +
        "}";
    public static final String SKY_FRAG =
        "#version 330 core\n" +
        "in vec3 vDir;\n" +
        "out vec4 FragColor;\n" +
        "uniform float uTime;\n" +
        "uniform vec3 uSunDir;\n" +
        "uniform vec3 uMoonDir;\n" +
        "uniform float uStars;\n" +
        "uniform float uClouds;\n" +
        "float dayAmount(float t){ float c = cos(6.2831853 * (fract(t) - 0.25)); return clamp((c+1.0)*0.5, 0.0, 1.0); }\n" +
        "float hash(vec3 p){ p = fract(p * 0.3183099 + vec3(0.1,0.2,0.3)); p += dot(p, p.yzx + 19.19); return fract(p.x * p.y * p.z * 93.533); }\n" +
        "float disc(vec3 dir, vec3 dirC, float r){ float d = acos(clamp(dot(dir, dirC), -1.0, 1.0)); float edge = 0.003; return smoothstep(r, r - edge, d); }\n" +
        "void main(){ vec3 dir = normalize(vDir); float y = clamp(dir.y*0.5+0.5, 0.0, 1.0); vec3 dayTop=vec3(0.45,0.70,1.00), dayHor=vec3(0.85,0.92,1.00); vec3 nTop=vec3(0.02,0.04,0.10), nHor=vec3(0.06,0.08,0.16); float dAmt = dayAmount(uTime); vec3 top = mix(nTop, dayTop, dAmt); vec3 hor = mix(nHor, dayHor, dAmt); vec3 ovTop=vec3(0.32,0.35,0.40), ovHor=vec3(0.50,0.53,0.57); top = mix(top, ovTop, uClouds); hor = mix(hor, ovHor, uClouds); vec3 col = mix(hor, top, pow(y, 1.2)); float sunMask = disc(dir, normalize(uSunDir), radians(2.8)); vec3 sunCol = vec3(1.0, 0.95, 0.82); col += sunCol * sunMask * dAmt * 2.0 * (1.0 - uClouds); float moonMask = disc(dir, normalize(uMoonDir), radians(2.1)); vec3 moonCol = vec3(0.95); col += moonCol * moonMask * (1.0 - dAmt) * 0.8 * (1.0 - uClouds); float starSeed = hash(floor(dir * 512.0)); float starOn = step(0.9975, starSeed); float tw = 0.5 + 0.5 * sin(6.28318 * (starSeed * 23.17 + uTime * 120.0)); float horizonFade = smoothstep(0.0, 0.25, y); float starVis = (1.0 - dAmt) * horizonFade; col += vec3(1.0) * starOn * tw * starVis * uStars * (1.0 - uClouds); FragColor = vec4(col, 1.0); }";

    // ---- cloud layer (Renderer; drifting quads at cloud height) ----
    public static final String CLOUD_VERT =
        "#version 330 core\n" +
        "layout(location=0) in vec3 aPos;\n" +
        "layout(location=1) in vec4 aColor;\n" +
        "uniform mat4 projection, view, model;\n" +
        "out vec4 vColor;\n" +
        "out vec3 vWorld;\n" +
        "void main(){ vColor = aColor; vWorld = (model * vec4(aPos,1.0)).xyz; gl_Position = projection * view * model * vec4(aPos,1.0); }";
    public static final String CLOUD_FRAG =
        "#version 330 core\n" +
        "in vec4 vColor;\n" +
        "in vec3 vWorld;\n" +
        "out vec4 FragColor;\n" +
        "uniform vec3 uCamPos;\n" +
        "uniform float uFogStart;\n" +
        "uniform vec3 uTint;\n" +
        "void main(){ float d = distance(vWorld, uCamPos); float fade = 1.0 - smoothstep(uFogStart, uFogStart * 1.6, d); FragColor = vec4(uTint, vColor.a * fade); }";

    // ---- fullscreen tint overlay (Renderer, underwater) ----
    public static final String OVERLAY_VERT =
        "#version 330 core\nlayout(location=0) in vec2 aPos;\nvoid main(){ gl_Position = vec4(aPos, 0.0, 1.0); }";
    public static final String OVERLAY_FRAG =
        "#version 330 core\nout vec4 FragColor;\nuniform vec3 uColor;\nuniform float uStrength;\nvoid main(){ FragColor = vec4(uColor, uStrength); }";

    // ---- 2D UI (GLUIRenderer) ----
    public static final String UI_VERT =
        "#version 330 core\n" +
        "layout(location=0) in vec2 aPos;\n" +
        "layout(location=1) in vec2 aUV;\n" +
        "layout(location=2) in vec4 aColor;\n" +
        "uniform mat4 uProjection;\n" +
        "out vec2 vUV;\n" +
        "out vec4 vColor;\n" +
        "void main(){ vUV = aUV; vColor = aColor; gl_Position = uProjection * vec4(aPos, 0.0, 1.0); }";
    public static final String UI_FRAG =
        "#version 330 core\n" +
        "in vec2 vUV;\n" +
        "in vec4 vColor;\n" +
        "out vec4 FragColor;\n" +
        "uniform sampler2D uTex;\n" +
        "void main(){ FragColor = vColor * texture(uTex, vUV); }";

    // ---- player model (PlayerRenderer) ----
    public static final String PLAYER_VERT =
        "#version 330 core\n" +
        "layout(location=0) in vec3 aPos;\n" +
        "layout(location=1) in vec2 aUV;\n" +
        "layout(location=2) in float aShade;\n" +
        "uniform mat4 projection, view, model;\n" +
        "out vec2 vUV;\n" +
        "out float vShade;\n" +
        "void main(){ vUV = aUV; vShade = aShade; gl_Position = projection * view * model * vec4(aPos,1.0); }";
    public static final String PLAYER_FRAG =
        "#version 330 core\n" +
        "in vec2 vUV;\n" +
        "in float vShade;\n" +
        "uniform sampler2D uTex;\n" +
        "out vec4 FragColor;\n" +
        "uniform float uBrightness;\n" +
        "void main(){ vec4 c = texture(uTex, vUV); if (c.a < 0.5) discard; FragColor = vec4(c.rgb * vShade * uBrightness, c.a); }";

    // ---- block outline (OutlineRenderer) ----
    public static final String OUTLINE_VERT =
        "#version 330 core\n" +
        "layout(location=0) in vec3 aPos;\n" +
        "uniform mat4 projection, view, model;\n" +
        "void main(){ gl_Position = projection * view * model * vec4(aPos,1.0); }";
    public static final String OUTLINE_FRAG =
        "#version 330 core\n" +
        "out vec4 FragColor;\n" +
        "uniform vec4 uColor;\n" +
        "void main(){ FragColor = uColor; }";

    // ---- world-space textured quads (WorldQuads: nametags, particles) ----
    public static final String WORLDQUADS_VERT =
        "#version 330 core\n" +
        "layout(location=0) in vec3 aPos;\n" +
        "layout(location=1) in vec2 aUV;\n" +
        "layout(location=2) in vec4 aColor;\n" +
        "uniform mat4 projection, view;\n" +
        "out vec2 vUV;\n" +
        "out vec4 vColor;\n" +
        "void main(){ vUV=aUV; vColor=aColor; gl_Position = projection * view * vec4(aPos,1.0); }";
    public static final String WORLDQUADS_FRAG =
        "#version 330 core\n" +
        "in vec2 vUV;\n" +
        "in vec4 vColor;\n" +
        "out vec4 FragColor;\n" +
        "uniform sampler2D uTex;\n" +
        "uniform float uAlphaTest;\n" +
        "void main(){\n" +
        "  vec4 c = texture(uTex, vUV) * vColor;\n" +
        "  if (uAlphaTest > 0.0 && c.a < uAlphaTest) discard;\n" +
        "  FragColor = c;\n" +
        "}";

    /** All program pairs (vert, frag) — iterated by ShaderBake. */
    public static final String[][] ALL = {
        {CHUNK_VERT, CHUNK_FRAG},
        {SKY_VERT, SKY_FRAG},
        {CLOUD_VERT, CLOUD_FRAG},
        {OVERLAY_VERT, OVERLAY_FRAG},
        {UI_VERT, UI_FRAG},
        {PLAYER_VERT, PLAYER_FRAG},
        {OUTLINE_VERT, OUTLINE_FRAG},
        {WORLDQUADS_VERT, WORLDQUADS_FRAG},
    };
}
