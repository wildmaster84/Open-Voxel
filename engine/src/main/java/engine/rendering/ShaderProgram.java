package engine.rendering;

import org.lwjgl.opengl.GL30;

public class ShaderProgram {
    private final int programId;
    private int vertexShaderId;
    private int fragmentShaderId;

    public ShaderProgram(String vertexSource, String fragmentSource) {
        vertexShaderId = createShader(vertexSource, GL30.GL_VERTEX_SHADER);
        fragmentShaderId = createShader(fragmentSource, GL30.GL_FRAGMENT_SHADER);

        programId = GL30.glCreateProgram();
        GL30.glAttachShader(programId, vertexShaderId);
        GL30.glAttachShader(programId, fragmentShaderId);
        GL30.glLinkProgram(programId);

        if (GL30.glGetProgrami(programId, GL30.GL_LINK_STATUS) == 0) {
            // Detach + delete both shaders before throwing — the caller
            // can't clean up what it never received.
            GL30.glDetachShader(programId, vertexShaderId);
            GL30.glDetachShader(programId, fragmentShaderId);
            GL30.glDeleteShader(vertexShaderId);
            GL30.glDeleteShader(fragmentShaderId);
            throw new RuntimeException("Error linking shader code: " + GL30.glGetProgramInfoLog(programId));
        }

        GL30.glDeleteShader(vertexShaderId);
        GL30.glDeleteShader(fragmentShaderId);
    }

    private int createShader(String source, int type) {
        int shaderId = GL30.glCreateShader(type);
        if (shaderId == 0) throw new RuntimeException("glCreateShader returned 0");
        GL30.glShaderSource(shaderId, source);
        GL30.glCompileShader(shaderId);

        if (GL30.glGetShaderi(shaderId, GL30.GL_COMPILE_STATUS) == 0) {
            GL30.glDeleteShader(shaderId); // don't leak the failed shader
            throw new RuntimeException("Error compiling shader code: " + GL30.glGetShaderInfoLog(shaderId));
        }

        return shaderId;
    }

    public void use() {
    	GL30.glUseProgram(programId);
    }

    public int getProgramId() {
        return programId;
    }
    
    public void delete() {
    	GL30.glDeleteProgram(programId);
    }
}
