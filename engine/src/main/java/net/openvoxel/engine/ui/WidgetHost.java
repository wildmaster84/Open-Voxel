package net.openvoxel.engine.ui;

import java.util.List;
import java.util.function.IntConsumer;

import net.openvoxel.engine.ui.widgets.Widget;

/**
 * Anything that owns a widget tree and can report the widgets inside it.
 * Implemented by {@code Screen} (builder-exported screens) and by the
 * server-driven UI screen, so engine services that bind to live widgets
 * (inventory slots, ...) work on both without knowing which is which.
 */
public interface WidgetHost {

    /** Every widget of {@code type} in the tree, containers included. */
    <T extends Widget> List<T> widgetsOf(Class<T> type);

    /** Installs (or clears, with null) the hook fired when a click lands
     *  outside every widget -- used to throw a held stack into the world. */
    void setOutsideClickHook(IntConsumer hook);
}
