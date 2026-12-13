package com.angelavatar.mods.bridge.event;

import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/** 主线程同步求值。subject 为同一事件内的去重键，载荷只在至少一位接收者通过筛选后生成。 */
public final class EventSignal {
    public final EventRegistry type;
    final String subject;
    private final Supplier<Map<String, Object>> factory;
    private Map<String, Object> data;

    public EventSignal(EventRegistry type, String subject, Supplier<Map<String, Object>> factory) {
        this.type = Objects.requireNonNull(type);
        this.subject = Objects.requireNonNull(subject);
        this.factory = Objects.requireNonNull(factory);
    }

    public static EventSignal of(EventRegistry type, Map<String, Object> data) {
        return new EventSignal(type, "", () -> data);
    }

    Map<String, Object> payload() {
        if (data == null) data = Map.copyOf(factory.get());
        return data;
    }
}
