package net.openvoxel.engine.rendering;

public final class ShaderSources {
    private ShaderSources() {}

    public static final String CHUNK_VERT =
        "#version 330 core\n" +
        "layout(location = 0) in vec3 position;\n" +
        "layout(location = 1) in vec2 texCoord;\n" +
        "layout(location = 2) in float texLayer;\n" +
        "layout(location = 3) in vec4 lightPack;\n" +
        "layout(location = 4) in vec2 chunkXZ;\n" +
        "out vec2 vTexCoord;\n" +
        "flat out float vLayer;\n" +
        "flat out int vEdgeMask;\n" +
        "flat out int vSurface;\n" +
        "out vec3 vRelativePos;\n" +
        "flat out vec2 vTileCount;\n" +
        "out float vAO;\n" +
        "out float vSkylight;\n" +
        "out float vBlockLight;\n" +
        "uniform mat4 projectionView;\n" +
        "uniform vec3 uChunkOffset;\n" +
        "uniform vec4 uCamFrac;\n" +
        "void main() {\n" +
        "  vec2 cc = floor(chunkXZ * 65535.0 + 0.5) - 32768.0;\n" +
        "  vec3 localPos = vec3(position.x * 16.0, position.y * 512.0, position.z * 16.0);\n" +
        "  localPos.x += (cc.x - uChunkOffset.x) * 16.0 - uCamFrac.x;\n" +
        "  localPos.y += uChunkOffset.y;\n" +
        "  localPos.z += (cc.y - uChunkOffset.z) * 16.0 - uCamFrac.y;\n" +
        "  vRelativePos = localPos; gl_Position = projectionView * vec4(localPos, 1.0);\n" +
        "  float tiles = floor(lightPack.w * 255.0 + 0.5);\n" +
        "  vTileCount = vec2(mod(tiles, 16.0) + 1.0, floor(tiles / 16.0) + 1.0);\n" +
        "  vTexCoord = texCoord * vTileCount;\n" +
        "  int packedLayer = int(floor(texLayer * 65535.0 + 0.5));\n" +
        "  vEdgeMask = packedLayer >> 12;\n" +
        "  vLayer = float(packedLayer & 511); vSurface = (packedLayer >> 9) & 7;\n" +
        "  vAO = lightPack.x;\n" +
        "  vSkylight = lightPack.y;\n" +
        "  vBlockLight = lightPack.z;\n" +
        "}";
    private static final String CHUNK_COMMON =
        "#version 330 core\n" +
        "in vec2 vTexCoord;\n" +
        "flat in float vLayer;\n" +
        "flat in int vEdgeMask;\n" +
        "flat in vec2 vTileCount;\n" +
        "flat in int vSurface;\n" +
        "in vec3 vRelativePos;\n" +
        "in float vAO;\n" +
        "in float vSkylight;\n" +
        "in float vBlockLight;\n" +
        "out vec4 FragColor;\n" +
        "uniform sampler2DArray blockTexture;\n" +
        "uniform float uFrameOffset;\n" +
        "uniform float uDayFactor;\n" +
        "uniform float uBlockEdgeStrength;\n" +
        "uniform vec4 uAtmosphere;\n" +
        "uniform vec3 uViewEye;\n" +
        "uniform vec4 uSun;\n" +
        "uniform vec4 uFogRange;\n" +
        "uniform vec4 uWater;\n" +
        "uniform vec3 uSkyTop;\n" +
        "uniform vec3 uSkyHorizon;\n" +
        "float shadowVisibility(vec3 n) { return 1.0; }\n" +
        "vec3 faceNormal(int face) {\n" +
        "    if (face == 1) return vec3(0,1,0);\n" +
        "    if (face == 2) return vec3(0,-1,0);\n" +
        "    if (face == 3) return vec3(-1,0,0);\n" +
        "    if (face == 4) return vec3(1,0,0);\n" +
        "    if (face == 5) return vec3(0,0,-1);\n" +
        "    return vec3(0,0,1);\n" +
        "}\n" +
        "float oldShade(vec3 n) {\n" +
        "    return n.y > 0.5 ? 1.0 : n.y < -0.5 ? 0.5 : abs(n.x) > 0.5 ? 0.6 : 0.8;\n" +
        "}\n" +
        "float classicLight(float ao) {\n" +
        "    return max(0.12, max(vSkylight * (0.2 + 0.8 * uDayFactor), vBlockLight) * ao);\n" +
        "}\n" +
        "vec3 sceneLight(vec3 n, float ao) {\n" +
        "    float day = uAtmosphere.x;\n" +
        "    float sun = max(dot(n,uSun.xyz),0.0) * uSun.w;\n" +
        "    float shade = (sun > 0.001 && vSkylight > 0.01) ? shadowVisibility(n) : 1.0;\n" +
        "    vec3 sky = mix(vec3(0.16,0.19,0.27), vec3(0.64,0.70,0.78), day);\n" +
        "    sky *= 1.0 - 0.26 * uAtmosphere.y;\n" +
        "    vec3 direct = mix(vec3(0.56,0.29,0.12), vec3(0.42,0.37,0.28), clamp(uSun.y*2.0,0.0,1.0));\n" +
        "    vec3 lit = sky + direct * sun * shade;\n" +
        "    vec3 block = vec3(1.0,0.83,0.60) * vBlockLight;\n" +
        "    return max(vec3(0.12), max(lit * vSkylight, block) * ao);\n" +
        "}\n" +
        "vec3 skyColor(vec3 dir) {\n" +
        "    return mix(uSkyHorizon,uSkyTop,pow(clamp(dir.y*0.5+0.5,0.0,1.0),1.2));\n" +
        "}\n" +
        "vec3 fogged(vec3 color) {\n" +
        "    if (uFogRange.z < 0.5) return color;\n" +
        "    vec3 ray = vRelativePos-uViewEye;\n" +
        "    float d = length(ray);\n" +
        "    if (uAtmosphere.w > 0.5) {\n" +
        "        // Shorter, blue-green visibility under water; red light is absorbed\n" +
        "        // faster than green/blue. Never apply air-horizon fog underwater.\n" +
        "        vec3 scatter = mix(vec3(0.018,0.055,0.09),vec3(0.055,0.27,0.39),uAtmosphere.x);\n" +
        "        scatter *= 1.0-0.25*uAtmosphere.y;\n" +
        "        vec3 transmission = exp(-max(0.0,d-0.6)*vec3(0.105,0.061,0.046));\n" +
        "        return mix(scatter,color,transmission);\n" +
        "    }\n" +
        "    if (d <= uFogRange.x) return color;\n" +
        "    return mix(color, skyColor(ray / max(d,0.001)), smoothstep(uFogRange.x,uFogRange.y,d));\n" +
        "}\n" +
        "vec3 terrainLight() {\n" +
        "    if (vSurface == 0 || vSurface == 7 || uAtmosphere.z < 0.5) return vec3(classicLight(vAO));\n" +
        "    vec3 n = faceNormal(vSurface);\n" +
        "    return sceneLight(n,clamp(vAO/oldShade(n),0.0,1.0));\n" +
        "}\n";
    private static final String OPAQUE_BODY =
        "void main() {\n" +
        "    vec4 tex = texture(blockTexture,vec3(vTexCoord,vLayer + uFrameOffset));\n" +
        "    vec3 brightness = terrainLight();\n" +
        "    if (vEdgeMask != 0 && uBlockEdgeStrength > 0.0) {\n" +
        "        vec2 footprint = fwidth(vTexCoord);\n" +
        "        vec2 visibility = smoothstep(vec2(0.035),vec2(0.09),footprint) * (1.0-smoothstep(vec2(0.24),vec2(0.50),footprint));\n" +
        "        vec2 lo = vec2((vEdgeMask & 1) != 0 ? vTexCoord.x : 32.0,(vEdgeMask & 4) != 0 ? vTexCoord.y : 32.0);\n" +
        "        vec2 hi = vec2((vEdgeMask & 2) != 0 ? vTileCount.x-vTexCoord.x : 32.0,(vEdgeMask & 8) != 0 ? vTileCount.y-vTexCoord.y : 32.0);\n" +
        "        vec2 edge = min(lo,hi);\n" +
        "        vec2 seam = (1.0-smoothstep(footprint*0.15,max(vec2(0.001),footprint*1.10),edge))*visibility;\n" +
        "        brightness *= 1.0-uBlockEdgeStrength*max(seam.x,seam.y);\n" +
        "    }\n" +
        "    FragColor = vec4(fogged(tex.rgb * brightness),tex.a);\n" +
        "}\n";
    private static final String TRANSLUCENT_BODY =
        "vec4 waterMaterial(vec4 tex, vec3 geom, float footprint, bool inside) {\n" +
        "    vec3 eye = normalize(uViewEye-vRelativePos+vec3(0.00001));\n" +
        "    if (uWater.w < 0.5) return vec4(tex.rgb*classicLight(inside ? 1.0 : oldShade(geom)),tex.a);\n" +
        "    vec3 n = geom;\n" +
        "    // World-anchored, continuous wave normals. Fade small ripples when\n" +
        "    // distant so they do not shimmer or form repeating bright lines.\n" +
        "    vec2 p = vRelativePos.xz + uWater.xy;\n" +
        "    float ripple = 0.0;\n" +
        "    if (abs(n.y) > 0.8) {\n" +
        "        float a = dot(p,vec2(0.49087385,0.29452431)) + uWater.z*1.8;\n" +
        "        float b = dot(p,vec2(-0.34361170,0.68722339)) - uWater.z*1.15;\n" +
        "        float fade = 1.0-smoothstep(0.16,0.70,footprint);\n" +
        "        ripple = (sin(a)+cos(b))*0.028*fade;\n" +
        "        n = normalize(n + vec3(cos(a)*0.075+sin(b)*0.045,0.0,sin(a)*0.06+cos(b)*0.08)*fade);\n" +
        "    }\n" +
        "    if (dot(n,eye)<0.0) n = -n;\n" +
        "    float facing = clamp(dot(n,eye),0.0,1.0);\n" +
        "    float depth = smoothstep(0.02,1.0,clamp(vAO,0.0,1.0));\n" +
        "    // Recognizably blue/teal even over yellow sand. Retain animated texture\n" +
        "    // detail, but avoid tinting the water with the asset's bright green base.\n" +
        "    float detail = clamp((tex.g-0.90)*0.65+(tex.b-0.84)*0.4,-0.10,0.10);\n" +
        "    vec3 body = mix(vec3(0.052,0.36,0.66),vec3(0.025,0.15,0.29),depth);\n" +
        "    body *= 1.0+detail+ripple;\n" +
        "    float skylight = max(vSkylight,0.12);\n" +
        "    if (inside) {\n" +
        "        // From below, the upper surface is visible through a transmission\n" +
        "        // window. Outside it, internal reflection darkens and obscures the\n" +
        "        // sky. This is a lightweight Snell-window approximation.\n" +
        "        float window = smoothstep(0.59,0.74,facing);\n" +
        "        float ambient = classicLight(1.0);\n" +
        "        vec3 reflection = mix(body,vec3(0.045,0.23,0.38),0.55)*ambient;\n" +
        "        vec3 transmission = mix(vec3(0.12,0.52,0.70),skyColor(-eye),0.36)*ambient;\n" +
        "        vec3 color = mix(reflection,transmission,window)*(1.0+detail+ripple*1.5);\n" +
        "        return vec4(color,mix(0.84,0.28,window));\n" +
        "    }\n" +
        "    float fresnel = 0.035+0.80*pow(1.0-facing,3.5);\n" +
        "    vec3 reflectDir = reflect(-eye,n);\n" +
        "    vec3 reflected = skyColor(reflectDir);\n" +
        "    vec3 light = uAtmosphere.z > 0.5 ? sceneLight(n,1.0) : vec3(classicLight(oldShade(geom)));\n" +
        "    float sparkle = pow(max(dot(reflectDir,uSun.xyz),0.0),100.0)*uSun.w;\n" +
        "    vec3 color = mix(body*light,reflected,fresnel*skylight);\n" +
        "    color += vec3(1.0,0.88,0.65)*sparkle*0.38*vSkylight;\n" +
        "    float opacity = mix(clamp(tex.a,0.64,0.76),0.80,depth)+fresnel*0.12;\n" +
        "    return vec4(color,clamp(opacity,0.64,0.94));\n" +
        "}\n" +
        "void main() {\n" +
        "    vec4 tex = texture(blockTexture,vec3(vTexCoord,vLayer+uFrameOffset));\n" +
        "    // Derivatives must be evaluated before nonuniform discard.\n" +
        "    vec3 dx = dFdx(vRelativePos);\n" +
        "    vec3 dy = dFdy(vRelativePos);\n" +
        "    if (tex.a <= 0.1) discard;\n" +
        "    bool inside = !gl_FrontFacing;\n" +
        "    if (inside && (vSurface != 7 || uAtmosphere.w < 0.5)) discard;\n" +
        "    vec4 col;\n" +
        "    if (vSurface == 7) {\n" +
        "        vec3 normal = normalize(cross(dx,dy));\n" +
        "        if (dot(normal,uViewEye-vRelativePos) < 0.0) normal = -normal;\n" +
        "        col = waterMaterial(tex,normal,length(abs(dx.xz)+abs(dy.xz)),inside);\n" +
        "    } else {\n" +
        "        col = vec4(tex.rgb * terrainLight(),tex.a);\n" +
        "    }\n" +
        "    FragColor = vec4(fogged(col.rgb),col.a);\n" +
        "}\n";
    private static final String SHADOW_FUNCTION =
        "uniform sampler2DShadow shadowMap;\n" +
        "uniform mat4 uLightVP;\n" +
        "uniform vec4 uShadow;\n" +
        "uniform float uShadowNearest;\n" +
        "float compareShadow(vec2 uv, float z) {\n" +
        "    if (uShadowNearest < 0.5) return texture(shadowMap,vec3(uv,z));\n" +
        "    // Some Vulkan formats lack linear depth filtering. Interpolate comparison\n" +
        "    // results manually, NOT stored depth values, for equivalent smooth PCF.\n" +
        "    vec2 p = uv/uShadow.y-0.5;\n" +
        "    vec2 f = fract(p);\n" +
        "    vec2 b = (floor(p)+0.5)*uShadow.y;\n" +
        "    float a = texture(shadowMap,vec3(b,z));\n" +
        "    float c = texture(shadowMap,vec3(b+vec2(uShadow.y,0),z));\n" +
        "    float d = texture(shadowMap,vec3(b+vec2(0,uShadow.y),z));\n" +
        "    float e = texture(shadowMap,vec3(b+vec2(uShadow.y),z));\n" +
        "    return mix(mix(a,c,f.x),mix(d,e,f.x),f.y);\n" +
        "}\n" +
        "float shadowVisibility(vec3 n) {\n" +
        "    if (uShadow.x < 0.5) return 1.0;\n" +
        "    // Bias in world/texel units instead of a fixed large normalized depth\n" +
        "    // offset. Offset along the geometric face normal before projection.\n" +
        "    float ndotl = clamp(dot(n,uSun.xyz),0.0,1.0);\n" +
        "    vec3 receiver = vRelativePos + n*(uShadow.z*0.28);\n" +
        "    vec4 clip = uLightVP * vec4(receiver,1.0);\n" +
        "    vec3 q = clip.xyz / clip.w * 0.5 + 0.5;\n" +
        "    if (q.x<=0.0 || q.x>=1.0 || q.y<=0.0 || q.y>=1.0 || q.z<=0.0 || q.z>=1.0) return 1.0;\n" +
        "    float slope = sqrt(max(0.0,1.0-ndotl*ndotl))/max(ndotl,0.18);\n" +
        "    float bias = clamp((0.35+0.70*min(slope,4.0))*uShadow.z*uShadow.w,0.00002,0.00060);\n" +
        "    // GL_LINEAR on a comparison sampler performs bilinear PCF. Four\n" +
        "    // weighted lookups avoid the old 25%-per-texel staircase on foliage.\n" +
        "    float lit = 0.0;\n" +
        "    for (int x=0;x<2;x++) for(int y=0;y<2;y++) {\n" +
        "        vec2 uv = q.xy + (vec2(x,y)-0.5)*(1.65*uShadow.y);\n" +
        "        lit += compareShadow(uv,q.z-bias);\n" +
        "    }\n" +
        "    float border = min(min(q.x,1.0-q.x),min(q.y,1.0-q.y));\n" +
        "    float fade = smoothstep(0.0,0.09,border);\n" +
        "    return mix(1.0,lit*0.25,fade);\n" +
        "}\n";

    private static String shadowVariant(String source) {
        return source.replace("float shadowVisibility(vec3 n) { return 1.0; }", SHADOW_FUNCTION);
    }
    public static final String CHUNK_FRAG = CHUNK_COMMON + OPAQUE_BODY;
    public static final String CHUNK_FRAG_CUTOUT = CHUNK_COMMON +
        "void main() {\n" +
        "  vec4 tex = texture(blockTexture,vec3(vTexCoord,vLayer+uFrameOffset));\n" +
        "  if (tex.a <= 0.1) discard;\n" +
        "  FragColor = vec4(fogged(tex.rgb * terrainLight()),tex.a);\n" +
        "}\n";
    public static final String CHUNK_FRAG_TRANSLUCENT = CHUNK_COMMON + TRANSLUCENT_BODY;
    public static final String CHUNK_FRAG_SHADOW = shadowVariant(CHUNK_FRAG);
    public static final String CHUNK_FRAG_TRANSLUCENT_SHADOW = shadowVariant(CHUNK_FRAG_TRANSLUCENT);
    public static final String SHADOW_DEPTH =
        "#version 330 core\n" +
        "void main() {}\n";
    public static final String SHADOW_DEPTH_CUTOUT =
        "#version 330 core\n" +
        "in vec2 vTexCoord;\n" +
        "flat in float vLayer;\n" +
        "uniform sampler2DArray blockTexture;\n" +
        "uniform float uFrameOffset;\n" +
        "void main() {\n" +
        "    vec2 size = vec2(textureSize(blockTexture,0).xy);\n" +
        "    vec2 dx = dFdx(vTexCoord)*size, dy = dFdy(vTexCoord)*size;\n" +
        "    float lod = max(0.0,log2(max(0.0001,max(length(dx),length(dy)))));\n" +
        "    // Use coverage, not any nonzero averaged alpha, for the light map.\n" +
        "    if (textureLod(blockTexture,vec3(vTexCoord,vLayer+uFrameOffset),lod).a < 0.45) discard;\n" +
        "}\n";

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

    public static final String OVERLAY_VERT =
        "#version 330 core\nlayout(location=0) in vec2 aPos;\nvoid main(){ gl_Position = vec4(aPos, 0.0, 1.0); }";
    public static final String OVERLAY_FRAG =
        "#version 330 core\nout vec4 FragColor;\nuniform vec3 uColor;\nuniform float uStrength;\nvoid main(){ FragColor = vec4(uColor, uStrength); }";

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

    public static final String[][] ALL = {
        {CHUNK_VERT, CHUNK_FRAG},
        {CHUNK_VERT, CHUNK_FRAG_CUTOUT},
        {CHUNK_VERT, CHUNK_FRAG_TRANSLUCENT},
        {SKY_VERT, SKY_FRAG},
        {CLOUD_VERT, CLOUD_FRAG},
        {OVERLAY_VERT, OVERLAY_FRAG},
        {UI_VERT, UI_FRAG},
        {PLAYER_VERT, PLAYER_FRAG},
        {OUTLINE_VERT, OUTLINE_FRAG},
        {WORLDQUADS_VERT, WORLDQUADS_FRAG},
        {CHUNK_VERT, CHUNK_FRAG_SHADOW},
        {CHUNK_VERT, CHUNK_FRAG_TRANSLUCENT_SHADOW},
        {CHUNK_VERT, SHADOW_DEPTH},
        {CHUNK_VERT, SHADOW_DEPTH_CUTOUT},
    };
}
