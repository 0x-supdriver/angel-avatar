package com.angelavatar.mods.bridge.event;

import java.util.ArrayDeque;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.BiFunction;

import com.angelavatar.mods.bridge.SendResult;
import com.angelavatar.mods.config.EventConfig;

/** 每代连接独享，主线程使用。只有发送队列接管事件后才消耗额度。 */
public final class EventPipeline {
    private record Key(EventRegistry type, String subject) {}
    private final LinkedHashMap<Key, Long> seen = new LinkedHashMap<>();
    private final EnumMap<EventRegistry, Long> last = new EnumMap<>(EventRegistry.class);
    private final ArrayDeque<Long> normal = new ArrayDeque<>();

    public SendResult submit(EventSignal signal, long tick, EventConfig config,
                             BiFunction<String, Map<String, Object>, SendResult> send) {
        var type = signal.type;
        var rule = config.rules().get(type);
        if (!rule.enabled()) return SendResult.FILTERED;
        boolean limited = type.group == EventRegistry.Group.NORMAL;
        Key key = rule.dedupTicks() == 0 ? null : new Key(type, signal.subject);
        if (key != null && recent(seen.get(key), tick, rule.dedupTicks())) return SendResult.FILTERED;
        if (recent(last.get(type), tick, rule.cooldownTicks())) return SendResult.FILTERED;
        if (limited) {
            while (!normal.isEmpty() && tick - normal.getFirst() >= 20) normal.removeFirst();
            if (normal.size() >= config.normalPerSecond()) return SendResult.FILTERED;
        }
        var result = send.apply(type.wireName(), signal.payload());
        if (result == SendResult.ACCEPTED) {
            if (key != null) {
                seen.putLast(key, tick);
                if (seen.size() > 256) seen.pollFirstEntry();
            }
            if (rule.cooldownTicks() > 0) last.put(type, tick);
            if (limited) normal.addLast(tick);
        }
        return result;
    }

    private static boolean recent(Long previous, long tick, int window) {
        return previous != null && tick - previous < window;
    }
}
