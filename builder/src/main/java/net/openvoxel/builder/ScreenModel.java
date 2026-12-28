package net.openvoxel.builder;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** Design-time description of one screen under edit. */
public class ScreenModel {

    public String name = "untitled";
    public float designW = 854, designH = 480;
    /** Canvas grid size in design px; snap rounds to it (1 = off). */
    public float gridSize = 4;
    /** Optional backdrop image path (in-game screenshot) drawn behind the
     *  design area so menu scale is judged against the real game. */
    public String backdrop = "";
    /** Root-level (canvas) widgets; containers own their children. */
    public final List<WidgetModel> widgets = new ArrayList<>();

    public WidgetModel addDefault(String type) {
        String id = uniqueId(type);
        WidgetModel m = WidgetModel.create(type, id, designW / 2f - 60, designH / 2f - 20);
        widgets.add(m);
        return m;
    }

    /** The list this widget lives in: root list or its parent's children. */
    public List<WidgetModel> parentListOf(WidgetModel m) {
        return m.parent == null ? widgets : m.parent.children;
    }

    public boolean remove(WidgetModel m) {
        return parentListOf(m).remove(m);
    }

    /** Move one step toward the top of z-order (rendered later). */
    public void raise(WidgetModel m) {
        move(m, 1);
    }

    /** Move one step toward the bottom of z-order (rendered earlier). */
    public void lower(WidgetModel m) {
        move(m, -1);
    }

    private void move(WidgetModel m, int dir) {
        List<WidgetModel> list = parentListOf(m);
        int i = list.indexOf(m);
        int j = i + dir;
        if (i >= 0 && j >= 0 && j < list.size()) {
            list.remove(i);
            list.add(j, m);
        }
    }

    public WidgetModel duplicate(WidgetModel m) {
        WidgetModel copy = m.copyTree(this::uniqueId);
        copy.parent = m.parent;
        List<WidgetModel> list = parentListOf(m);
        list.add(list.indexOf(m) + 1, copy);
        return copy;
    }

    public String uniqueId(String base) {
        int n = 1;
        while (idTaken(base + n)) n++;
        return base + n;
    }

    private boolean idTaken(String id) {
        return idTakenIn(widgets, id);
    }

    private boolean idTakenIn(List<WidgetModel> list, String id) {
        for (WidgetModel m : list) {
            if (m.id.equals(id)) return true;
            if (idTakenIn(m.children, id)) return true;
        }
        return false;
    }

    /** Rewire transient parent pointers after load/copy. */
    public void fixParents() {
        for (WidgetModel m : widgets) fixParents(m, null);
    }

    /** Validation: non-empty itemslot slotIds bound by more than one slot in
     *  this screen (each occurrence listed once, sorted). The runtime binder
     *  would drive both widgets from the same inventory slot. */
    public java.util.List<String> duplicateSlotIds() {
        java.util.Map<String, Integer> counts = new java.util.LinkedHashMap<>();
        countSlotIds(widgets, counts);
        java.util.List<String> dups = new ArrayList<>();
        for (java.util.Map.Entry<String, Integer> e : counts.entrySet()) {
            if (e.getValue() > 1) dups.add(e.getKey());
        }
        return dups;
    }

    private static void countSlotIds(List<WidgetModel> list, java.util.Map<String, Integer> counts) {
        for (WidgetModel m : list) {
            if (m.type.equals("itemslot")) {
                String id = m.prop("slotId").trim();
                if (!id.isEmpty()) counts.merge(id, 1, Integer::sum);
            } else if (m.type.equals("invgrid")) {
                // the grid binds "<base>:<start+i>" for each of its slots
                String base = m.prop("slotBase").trim();
                if (!base.isEmpty()) {
                    int count = Math.max(1, (int) WidgetFactory.parseFloat(m.prop("count"), 10f));
                    int start = (int) WidgetFactory.parseFloat(m.prop("slotStart"), 0f);
                    for (int i = 0; i < count; i++) counts.merge(base + ":" + (start + i), 1, Integer::sum);
                }
            }
            countSlotIds(m.children, counts);
        }
    }

    private static void fixParents(WidgetModel m, WidgetModel parent) {
        m.parent = parent;
        for (WidgetModel c : m.children) fixParents(c, m);
    }

    /** Replace contents in place (canvas/inspector hold this instance). */
    public void copyFrom(ScreenModel other) {
        name = other.name;
        designW = other.designW;
        designH = other.designH;
        gridSize = other.gridSize;
        backdrop = other.backdrop;
        widgets.clear();
        widgets.addAll(other.widgets);
        fixParents();
    }

    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        o.put("name", name);
        o.put("designW", designW);
        o.put("designH", designH);
        o.put("gridSize", gridSize);
        o.put("backdrop", backdrop);
        JSONArray arr = new JSONArray();
        for (WidgetModel m : widgets) arr.put(m.toJson());
        o.put("widgets", arr);
        return o;
    }

    public static ScreenModel fromJson(JSONObject o) {
        ScreenModel s = new ScreenModel();
        s.name = o.optString("name", "untitled");
        s.designW = o.optFloat("designW", 854);
        s.designH = o.optFloat("designH", 480);
        s.gridSize = o.optFloat("gridSize", 4);
        s.backdrop = o.optString("backdrop", "");
        JSONArray arr = o.optJSONArray("widgets");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) s.widgets.add(WidgetModel.fromJson(arr.getJSONObject(i)));
        }
        s.fixParents();
        return s;
    }
}
