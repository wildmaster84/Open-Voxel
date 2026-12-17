package net.openvoxel.engine.events;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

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
