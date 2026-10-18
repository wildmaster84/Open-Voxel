import net.openvoxel.engine.character.CustomModel;
import net.openvoxel.engine.character.ModelData;
import java.nio.file.Files;
import java.nio.file.Path;

public class ModelImportTest {
    public static void main(String[] args) throws Exception {
        String json = Files.readString(Path.of(args[0]));
        CustomModel.Loaded loaded = CustomModel.parse(json);
        if (loaded == null) { System.out.println("FAIL: parse returned null"); return; }
        ModelData d = loaded.data;
        System.out.println("parts: " + d.parts.size() + ", verts: " + d.vertices.length / ModelData.STRIDE + ", tex: " + d.texWidth + "x" + d.texHeight);
        for (ModelData.Part p : d.parts) {
            System.out.printf("  %-8s pivot(%.3f,%.3f,%.3f) verts=%d%n", p.name, p.px, p.py, p.pz, p.vertexCount);
        }
        System.out.println("embedded texture: " + loaded.texturePath);
        for (ModelData.Part p : d.parts) {
            for (int i = p.startVertex * ModelData.STRIDE; i < (p.startVertex + p.vertexCount) * ModelData.STRIDE; i += ModelData.STRIDE) {
                float x = d.vertices[i], y = d.vertices[i + 1], z = d.vertices[i + 2];
                if (Math.abs(x) > 1.6f || Math.abs(z) > 1.6f || y < -0.3f || y > 3.1f) {
                    System.out.println("FAIL: vertex out of envelope at part " + p.name);
                    return;
                }
            }
        }
        System.out.println("PASS");
    }
}
