package net.openvoxel.engine.ui.widgets;

import net.openvoxel.engine.rendering.Camera;

import org.lwjgl.glfw.GLFW;

/**
 * Chat input box (T key, Minecraft-style): a single text field at the
 * bottom of the screen. Enter sends via the callback and closes; ESC
 * just closes. Does NOT pause input handling — players keep moving
 * while typing, like MC.
 */
public class ChatScreen extends Screen {
    /** Receives the submitted text. Called on the UI thread. */
    public interface SubmitListener {
        void submit(String message);
    }

    private final SubmitListener onSubmit;
    private TextField field;

    /** Sent-message history (chat + /commands), shared across opens.
     *  UP recalls older entries, DOWN walks back toward the draft. */
    private static final java.util.LinkedList<String> HISTORY = new java.util.LinkedList<>();
    private static final int HISTORY_MAX = 50;
    /** Position in HISTORY; == HISTORY.size() means "live draft". */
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
        super.onKeyPress(key); // TextField editing + ESC close
    }

    private void historyUp() {
        if (field == null || HISTORY.isEmpty() || histPos == 0) return;
        if (histPos == HISTORY.size()) draft = field.getText(); // save draft once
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

    /** The current draft text (used when the screen is closed unexpectedly). */
    public String getDraft() {
        return field != null ? field.getText() : "";
    }
}
