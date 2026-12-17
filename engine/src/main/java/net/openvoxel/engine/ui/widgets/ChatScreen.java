package net.openvoxel.engine.ui.widgets;

import net.openvoxel.engine.rendering.Camera;

import org.lwjgl.glfw.GLFW;

public class ChatScreen extends Screen {
    public interface SubmitListener {
        void submit(String message);
    }

    private final SubmitListener onSubmit;
    private TextField field;

    private static final java.util.LinkedList<String> HISTORY = new java.util.LinkedList<>();
    private static final int HISTORY_MAX = 50;
    private int histPos = HISTORY.size();
    private String draft = "";

    public ChatScreen(Camera camera, SubmitListener onSubmit) {
        super(camera);
        this.onSubmit = onSubmit;
    }

    @Override
    protected void build(float w, float h) {
        float fieldH = 22f;
        float margin = 6f;
        field = add(new TextField(margin, h - fieldH - 6f, w - margin * 2f, fieldH, ""));
        field.setFocused(true);
        field.maxLength(256);
    }

    @Override
    public void onKeyPress(int key) {
        if (key == GLFW.GLFW_KEY_UP) {
            historyUp();
            return;
        }
        if (key == GLFW.GLFW_KEY_DOWN) {
            historyDown();
            return;
        }
        if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) {
            String text = field != null ? field.getText().trim() : "";
            if (!text.isEmpty()) pushHistory(text);
            close();
            if (!text.isEmpty() && onSubmit != null) onSubmit.submit(text);
            return;
        }
        super.onKeyPress(key);
    }

    private void historyUp() {
        if (field == null || HISTORY.isEmpty() || histPos == 0) return;
        if (histPos == HISTORY.size()) draft = field.getText();
        histPos--;
        field.setText(HISTORY.get(histPos));
    }

    private void historyDown() {
        if (field == null || histPos >= HISTORY.size()) return;
        histPos++;
        field.setText(histPos == HISTORY.size() ? draft : HISTORY.get(histPos));
    }

    private static void pushHistory(String message) {
        if (!HISTORY.isEmpty() && HISTORY.getLast().equals(message)) return;
        HISTORY.addLast(message);
        while (HISTORY.size() > HISTORY_MAX) HISTORY.removeFirst();
    }

    @Override
    public void onClose() {
        net.openvoxel.engine.ui.ChatHud.setInputOpen(false);
        super.onClose();
    }

    public String getDraft() {
        return field != null ? field.getText() : "";
    }
}
