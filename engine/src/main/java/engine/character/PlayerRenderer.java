package engine.character;

import engine.rendering.ShaderProgram;
import engine.rendering.Texture;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.lwjgl.opengl.GL30;
import org.lwjgl.system.MemoryUtil;

import java.nio.FloatBuffer;

/**
 * Renders a player model (debug Steve by default, custom .bbmodel after
 * import). Vertices are baked by ModelBuilder; per frame, each part gets a
 * model matrix T(feet) . Ry(bodyYaw) . T(pivot) . [Ry(headYaw)] . Rx(swing)
 * . T(-pivot). Parts animate by normalized name; unknown parts are static.
 * Fullbright, no backface culling (double-sided parts tolerate any winding).
 */
public final class PlayerRenderer {
    private int vao = 0, vbo = 0;
    private ShaderProgram shader;
    private int uProj, uView, uModel;

    private ModelData model;
    private ModelData defaultModel;
    private Texture skin;
    private Texture defaultSkin;
    private boolean ownsSkin; // custom texture to dispose on switch

    private final FloatBuffer matBuf = MemoryUtil.memAllocFloat(16);
    private final Matrix4f tmp = new Matrix4f();

    private void ensureInit() {
        if (shader == null) {
            String v = "#version 330 core\n" +
                    "layout(location=0) in vec3 aPos;\n" +
                    "layout(location=1) in vec2 aUV;\n" +
                    "uniform mat4 projection, view, model;\n" +
                    "out vec2 vUV;\n" +
                    "void main(){ vUV = aUV; gl_Position = projection * view * model * vec4(aPos,1.0); }";
            String f = "#version 330 core\n" +
                    "in vec2 vUV;\n" +
                    "uniform sampler2D uTex;\n" +
                    "out vec4 FragColor;\n" +
                    "void main(){ vec4 c = texture(uTex, vUV); if (c.a < 0.5) discard; FragColor = c; }";
            shader = new ShaderProgram(v, f);
            int prog = shader.getProgramId();
            uProj  = GL30.glGetUniformLocation(prog, "projection");
            uView  = GL30.glGetUniformLocation(prog, "view");
            uModel = GL30.glGetUniformLocation(prog, "model");
        }
        if (defaultSkin == null) defaultSkin = new Texture("textures/player/debug_skin.png");
        if (defaultModel == null) defaultModel = PlayerModel.createDefault();
        if (model == null) { model = defaultModel; skin = defaultSkin; }
        if (vao == 0) uploadVBO();
    }

    private void uploadVBO() {
        if (vbo != 0) GL30.glDeleteBuffers(vbo);
        if (vao != 0) GL30.glDeleteVertexArrays(vao);
        vao = GL30.glGenVertexArrays();
        vbo = GL30.glGenBuffers();
        float[] verts = model.vertices;
        FloatBuffer fb = MemoryUtil.memAllocFloat(verts.length);
        fb.put(verts).flip();
        GL30.glBindVertexArray(vao);
        GL30.glBindBuffer(GL30.GL_ARRAY_BUFFER, vbo);
        GL30.glBufferData(GL30.GL_ARRAY_BUFFER, fb, GL30.GL_STATIC_DRAW);
        MemoryUtil.memFree(fb);
        GL30.glEnableVertexAttribArray(0);
        GL30.glVertexAttribPointer(0, 3, GL30.GL_FLOAT, false, 5 * Float.BYTES, 0L);
        GL30.glEnableVertexAttribArray(1);
        GL30.glVertexAttribPointer(1, 2, GL30.GL_FLOAT, false, 5 * Float.BYTES, 3L * Float.BYTES);
        GL30.glBindVertexArray(0);
    }

    /** Swaps in a custom model. tex may be null to keep the default skin.
     *  Safe before the first render (GL resources build lazily). */
    public void setModel(ModelData data, Texture tex) {
        if (ownsSkin && skin != null) skin.cleanup();
        ownsSkin = false;
        if (shader == null) {
            // Not initialized yet — defer GL work to first render.
            this.model = data;
            if (tex != null) { this.skin = tex; ownsSkin = true; }
            return;
        }
        this.model = data;
        this.skin = tex != null ? tex : defaultSkin;
        this.ownsSkin = tex != null;
        uploadVBO();
    }

    /** Keeps the current model, swaps only the skin texture. */
    public void setSkin(Texture tex) {
        if (tex == null) return;
        if (ownsSkin && skin != null) skin.cleanup();
        skin = tex;
        ownsSkin = true;
    }


    /**
     * @param feet      world position of the player's feet
     * @param bodyYawDeg  body facing (degrees, same convention as camera yaw)
     * @param headYawDeg  head yaw relative to the body (degrees)
     * @param headPitchDeg head pitch (degrees, camera convention)
     * @param walkPhase advance with distance walked (radians)
     * @param walkAmount 0..1, fades the swing when standing still
     */
    public void render(Vector3f feet, float bodyYawDeg, float headYawDeg, float headPitchDeg,
                       float walkPhase, float walkAmount,
                       Matrix4f projection, Matrix4f view) {
        ensureInit();

        boolean wasCull = GL30.glIsEnabled(GL30.GL_CULL_FACE);
        if (wasCull) GL30.glDisable(GL30.GL_CULL_FACE);

        shader.use();
        projection.get(0, matBuf); GL30.glUniformMatrix4fv(uProj, false, matBuf);
        view.get(0, matBuf);       GL30.glUniformMatrix4fv(uView, false, matBuf);
        skin.bind();
        GL30.glBindVertexArray(vao);

        float swing = (float) Math.sin(walkPhase) * 0.8f * walkAmount;
        for (ModelData.Part part : model.parts) {
            if (part.vertexCount == 0) continue;
            float angle = 0f, localYaw = 0f;
            switch (part.name) {
                case "head":
                    angle = (float) Math.toRadians(-headPitchDeg);
                    localYaw = (float) Math.toRadians(headYawDeg);
                    break;
                case "arm_l": angle = swing; break;
                case "arm_r": angle = -swing; break;
                case "leg_l": angle = -swing; break;
                case "leg_r": angle = swing; break;
                default: break; // static
            }
            tmp.identity()
                    .translate(feet.x, feet.y, feet.z)
                    .rotateY((float) Math.toRadians(bodyYawDeg))
                    .translate(part.px, part.py, part.pz)
                    .rotateY(localYaw)
                    .rotateX(angle)
                    .translate(-part.px, -part.py, -part.pz);
            tmp.get(0, matBuf);
            GL30.glUniformMatrix4fv(uModel, false, matBuf);
            GL30.glDrawArrays(GL30.GL_TRIANGLES, part.startVertex, part.vertexCount);
        }

        GL30.glBindVertexArray(0);
        GL30.glUseProgram(0);
        if (wasCull) GL30.glEnable(GL30.GL_CULL_FACE);
    }

    public void dispose() {
        if (vbo != 0) GL30.glDeleteBuffers(vbo);
        if (vao != 0) GL30.glDeleteVertexArrays(vao);
        if (shader != null) shader.delete();
        if (defaultSkin != null) defaultSkin.cleanup();
        if (ownsSkin && skin != null) skin.cleanup();
        MemoryUtil.memFree(matBuf); // native buffer — was leaking per dispose
        vbo = vao = 0; shader = null;
        model = null; defaultModel = null;
        defaultSkin = null; skin = null; ownsSkin = false;
    }
}
