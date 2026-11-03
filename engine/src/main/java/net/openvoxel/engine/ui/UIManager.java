package net.openvoxel.engine.ui;

import org.lwjgl.glfw.GLFW;

import net.openvoxel.engine.gui.GUI;

import java.util.ArrayList;
import java.util.List;

public class UIManager {
    
    private static final UIManager INSTANCE = new UIManager();
    
    private final List<GUI> activeGUIs = new ArrayList<>();
    
    private long window = 0;
    private boolean cursorWasDisabled = false;
    
    private UIManager() {}
    
    public static UIManager get() {
        return INSTANCE;
    }

    public void setWindow(long window) {
        this.window = window;
        // NOTE: no char callback here — VoxelEngine.installMenuInput owns it
        // (gated on hasActiveGUIs, same onCharTyped target). A second one
        // would replace/BE replaced and leak the native Callback.
    }

    public long getWindow() {
        return window;
    }
    
    public void openGUI(GUI gui) {
        if (gui == null) {
            throw new IllegalArgumentException("GUI cannot be null");
        }
        
        boolean wasEmpty = activeGUIs.isEmpty();
        activeGUIs.add(gui);
        gui.onOpen();
        
        if (wasEmpty) {
            showCursor();
            lastOpenNanos = System.nanoTime();
        }
    }

    public void closeTopGUI() {
        if (!activeGUIs.isEmpty()) {
            GUI gui = activeGUIs.remove(activeGUIs.size() - 1);
            gui.onClose();
            
            if (activeGUIs.isEmpty()) {
                hideCursor();
                lastCloseNanos = System.nanoTime();
            }
        }
    }

    private long lastCloseNanos = 0;
    private long lastOpenNanos = 0;

    /** Timestamp (System.nanoTime) of the most recent GUI close. */
    public long getLastCloseNanos() { return lastCloseNanos; }

    public void closeAllGUIs() {
        while (!activeGUIs.isEmpty()) {
            closeTopGUI();
        }
    }

    public void closeAll() {
        closeAllGUIs();
    }

    public void tick(long tickDelta) {
        // Tick all GUIs in order (defensive copy to avoid concurrent modification)
        List<GUI> guisCopy = new ArrayList<>(activeGUIs);
        for (GUI gui : guisCopy) {
            gui.onTick(tickDelta);
        }
    }
    
    public void render() {
        // Defensive copy like tick(): a GUI may close another GUI (or
        // itself) mid-render, which would CME the live list.
        List<GUI> guisCopy = new ArrayList<>(activeGUIs);
        for (GUI gui : guisCopy) {
            gui.render();
        }
    }

    public void onMouseClick(int x, int y, int button) {
        if (!activeGUIs.isEmpty()) {
            GUI topGUI = activeGUIs.get(activeGUIs.size() - 1);
            topGUI.onMouseClick(x, y, button);
        }
    }

    public void onScroll(int x, int y, double dy) {
        if (!activeGUIs.isEmpty()) {
            GUI topGUI = activeGUIs.get(activeGUIs.size() - 1);
            topGUI.onScroll(x, y, dy);
        }
    }

    public void onKeyPress(int key) {
        if (!activeGUIs.isEmpty()) {
            // Mirror of InputHandler's close-suppression: the ESC PRESS event
            // that opened this GUI (queued before handleClicks saw the key)
            // can arrive here right after the open and instantly close it.
            // Swallow ESC within a short window of the open.
            if (key == org.lwjgl.glfw.GLFW.GLFW_KEY_ESCAPE
                    && System.nanoTime() - lastOpenNanos < 200_000_000L) {
                return;
            }
            GUI topGUI = activeGUIs.get(activeGUIs.size() - 1);
            topGUI.onKeyPress(key);
        }
    }

    public void onCharTyped(int codepoint) {
        if (!activeGUIs.isEmpty()) {
            GUI topGUI = activeGUIs.get(activeGUIs.size() - 1);
            topGUI.onCharTyped(codepoint);
        }
    }
    
    public boolean hasActiveGUIs() {
        return !activeGUIs.isEmpty();
    }

    private void showCursor() {
        if (window == 0) {
            return;
        }

        int currentMode = GLFW.glfwGetInputMode(window, GLFW.GLFW_CURSOR);
        cursorWasDisabled = (currentMode == GLFW.GLFW_CURSOR_DISABLED);

        GLFW.glfwSetInputMode(window, GLFW.GLFW_CURSOR, GLFW.GLFW_CURSOR_NORMAL);
        if (cursorWasDisabled) {
            // Spawn the visible cursor at window center — the captured
            // virtual position is wherever the player's look left it,
            // which made the cursor appear at a weird spot.
            int[] w = new int[1], h = new int[1];
            GLFW.glfwGetWindowSize(window, w, h);
            GLFW.glfwSetCursorPos(window, w[0] / 2.0, h[0] / 2.0);
        }
    }

    private void hideCursor() {
        if (window == 0) {
            return;
        }

        if (cursorWasDisabled) {
            GLFW.glfwSetInputMode(window, GLFW.GLFW_CURSOR, GLFW.GLFW_CURSOR_DISABLED);
        }
    }
}
