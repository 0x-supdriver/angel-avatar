package com.angelavatar.mods.bridge.telemetry;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Function;
import com.angelavatar.mods.bridge.SendResult;

/** 每个假人的主线程待确认表。重连保留业务结果，不复用旧会话的网络帧。 */
public final class TaskResultOutbox {
    private static final int RETRY_TICKS = 60;
    private static final int WINDOW = 16;
    private static final int PER_TICK = 4;
    private final Map<String, Pending> pending = new LinkedHashMap<>();

    private static final class Pending {
        final Map<String, Object> data;
        long generation;
        long retryAt;
        boolean sent;
        int delay;

        Pending(Map<String, Object> data) { this.data = Map.copyOf(data); }
    }

    public void add(Map<String, Object> data) {
        pending.putIfAbsent((String) data.get("task_id"), new Pending(data));
    }

    public boolean acknowledge(String id, long generation) {
        Pending item = pending.get(id);
        return item != null && item.sent && item.generation == generation && pending.remove(id, item);
    }

    public int size() { return pending.size(); }

    public void flush(long tick, long generation, Function<Map<String, Object>, SendResult> send) {
        int inspected = 0;
        int sent = 0;
        for (Pending item : pending.values()) {
            if (++inspected > WINDOW || sent >= PER_TICK) break;
            if (item.sent && item.generation == generation && tick < item.retryAt) continue;
            if (send.apply(item.data) != SendResult.ACCEPTED) break;
            item.delay = item.sent && item.generation == generation
                    ? Math.min(1200, item.delay * 2) : RETRY_TICKS;
            item.sent = true;
            item.generation = generation;
            item.retryAt = tick + item.delay;
            sent++;
        }
    }
}
