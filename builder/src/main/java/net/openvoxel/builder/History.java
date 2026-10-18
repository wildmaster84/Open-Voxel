package net.openvoxel.builder;

import org.json.JSONObject;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Snapshot-based undo/redo: the whole ScreenModel serializes to JSON, which
 * is small and total (no per-command bookkeeping). commit() before each
 * mutation; undo/redo restore in place so canvas/inspector keep working.
 */
public class History {

    private static final int CAP = 100;

    private final Deque<String> undo = new ArrayDeque<>();
    private final Deque<String> redo = new ArrayDeque<>();

    /** Snapshot the model BEFORE mutating it. */
    public void commit(ScreenModel m) {
        push(m.toJson().toString());
    }

    /** Push a pre-captured snapshot (used by applyInspector diffing). */
    public void push(String snapshotJson) {
        undo.push(snapshotJson);
        while (undo.size() > CAP) undo.removeLast();
        redo.clear();
    }

    public boolean canUndo() { return !undo.isEmpty(); }
    public boolean canRedo() { return !redo.isEmpty(); }

    /** Drop all history (new project / load). */
    public void clear() {
        undo.clear();
        redo.clear();
    }

    public void undo(ScreenModel m) {
        if (undo.isEmpty()) return;
        redo.push(m.toJson().toString());
        restore(m, undo.pop());
    }

    public void redo(ScreenModel m) {
        if (redo.isEmpty()) return;
        undo.push(m.toJson().toString());
        restore(m, redo.pop());
    }

    private static void restore(ScreenModel m, String json) {
        m.copyFrom(ScreenModel.fromJson(new JSONObject(json)));
    }
}
