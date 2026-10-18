package net.openvoxel.engine.ui;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Registry of debug-info providers for the F3 overlay. The engine core
 * (fps, memory, threads, chunk/mesh stats) is built in; anything else
 * (network stats from the client, plugin stats, ...) registers here without
 * the engine depending on it.
 */
public final class DebugInfo {
    private DebugInfo() {}

    /** One line of the overlay. */
    public interface Provider {
        /** Called once per overlay refresh (~250ms). Add lines to {@code out}. */
        void provide(List<String> out);
    }

    private static final List<Provider> providers = new CopyOnWriteArrayList<>();

    public static void register(Provider p) {
        providers.add(p);
    }

    public static void unregister(Provider p) {
        providers.remove(p);
    }

    public static void collect(List<String> out) {
        for (Provider p : providers) {
            try {
                p.provide(out);
            } catch (Throwable t) {
                out.add("[debug-provider threw: " + t + "]");
            }
        }
    }
}
