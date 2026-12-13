package com.angelavatar.mods.bridge.telemetry;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.LongSupplier;

import com.angelavatar.mods.bridge.SendResult;

/** 每个假人的主线程待确认表。重连保留业务结果，不复用旧会话的网络帧。 */
public final class TaskResultOutbox {
    private static final int RETRY_TICKS = 60;
    private static final int LIMIT = 10;
    private static final long TTL_NANOS = TimeUnit.MINUTES.toNanos(5);
    private static final int PER_TICK = 4;
    private final LinkedHashMap<String, Pending> pending = new LinkedHashMap<>();
    private final LongSupplier clock;

    public TaskResultOutbox() { this(System::nanoTime); }

    TaskResultOutbox(LongSupplier clock) { this.clock = clock; }

    private static final class Pending {
        final Map<String, Object> data;
        final long createdAt;
        long generation;
        long retryAt;
        boolean sent;
        int delay;

        Pending(Map<String, Object> data, long createdAt) {
            this.data = Map.copyOf(data);
            this.createdAt = createdAt;
        }
    }

    public void add(Map<String, Object> data) {
        long now = clock.getAsLong();
        expire(now);
        String id = (String) data.get("task_id");
        if (pending.containsKey(id)) return;
        pending.put(id, new Pending(data, now));
        if (pending.size() > LIMIT) pending.pollFirstEntry();
    }

    // 插入序就是到期序。重发、断线和重连均不延长五分钟期限。
    private void expire(long now) {
        while (!pending.isEmpty() && now - pending.firstEntry().getValue().createdAt >= TTL_NANOS) {
            pending.pollFirstEntry();
        }
    }

    public boolean acknowledge(String id, long generation) {
        expire(clock.getAsLong());
        Pending item = pending.get(id);
        return item != null && item.sent && item.generation == generation && pending.remove(id, item);
    }

    public int size() {
        expire(clock.getAsLong());
        return pending.size();
    }

    public void flush(long tick, long generation, Function<Map<String, Object>, SendResult> send) {
        expire(clock.getAsLong());
        int sent = 0;
        for (Pending item : pending.values()) {
            if (sent >= PER_TICK) break;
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
