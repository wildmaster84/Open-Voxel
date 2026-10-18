package net.openvoxel.engine.events;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Global event bus. Listeners may be registered from any thread (net,
 * world-gen, render), and events fire from the game/render thread — so
 * the registry is concurrent and listener lists are copy-on-write.
 * Iterating a snapshot means a listener registered mid-fire is picked up
 * on the NEXT fire (never partially applied).
 */
public class GameEventManager {
    private final Map<Class<?>, List<Consumer<GameEvent>>> listeners = new ConcurrentHashMap<>();

    @SuppressWarnings("unchecked")
    public <T extends GameEvent> void register(Class<T> eventType, Consumer<T> listener) {
        listeners.computeIfAbsent(eventType, k -> new CopyOnWriteArrayList<>())
                 .add((Consumer<GameEvent>) listener);
    }

    public void fire(GameEvent event) {
        List<Consumer<GameEvent>> list = listeners.get(event.getClass());
        if (list != null) {
            for (Consumer<GameEvent> l : list) l.accept(event);
        }
    }
}
