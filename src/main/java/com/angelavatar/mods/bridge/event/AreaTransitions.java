package com.angelavatar.mods.bridge.event;

import java.util.List;
import java.util.Map;
import java.util.Set;

/** 每个假人的区域基线。首次观察静默，连续两次采样一致才提交变化。 */
final class AreaTransitions {
    record Site(String id, long startChunk) {}
    enum Terrain { SURFACE, CAVE, UNCERTAIN }

    private final Stable<Set<Site>> sites = new Stable<>();
    private final Stable<Terrain> terrain = new Stable<>();

    void reset() {
        sites.reset();
        terrain.reset();
    }

    EventSignal structures(String dim, Set<Site> current) {
        if (current == null) {
            sites.reset();
            return null;
        }
        var previous = sites.observe(current);
        if (previous == null) return null;
        return new EventSignal(EventRegistry.STRUCTURE_CHANGED, dim, () -> Map.of(
                "dim", dim, "entered", difference(current, previous), "exited", difference(previous, current)));
    }

    private static List<String> difference(Set<Site> a, Set<Site> b) {
        return a.stream().filter(site -> !b.contains(site)).map(Site::id).sorted().toList();
    }

    EventSignal environment(String dim, Terrain current) {
        if (current == null) {
            terrain.reset();
            return null;
        }
        if (current == Terrain.UNCERTAIN) {
            terrain.pending = null;
            return null;
        }
        var previous = terrain.observe(current);
        if (previous == null) return null;
        String from = previous == Terrain.CAVE ? "cave" : "surface";
        String to = current == Terrain.CAVE ? "cave" : "surface";
        return new EventSignal(EventRegistry.ENVIRONMENT_CHANGED, dim + "/" + to,
                () -> Map.of("dim", dim, "from", from, "to", to));
    }

    private static final class Stable<T> {
        private T value;
        private T pending;

        void reset() { value = pending = null; }

        T observe(T sample) {
            if (value == null || value.equals(sample)) {
                value = sample;
                pending = null;
                return null;
            }
            if (!sample.equals(pending)) {
                pending = sample;
                return null;
            }
            T old = value;
            value = sample;
            pending = null;
            return old;
        }
    }
}
