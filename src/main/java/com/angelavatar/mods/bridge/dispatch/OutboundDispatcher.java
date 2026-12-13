package com.angelavatar.mods.bridge.dispatch;

import java.util.*;
import java.util.concurrent.*;
import com.angelavatar.mods.bridge.SendResult;
import com.angelavatar.mods.bridge.protocol.BridgeEnvelope;
import com.angelavatar.mods.bridge.transport.BridgeTransport;

/** 每个物理连接独享一个串行出口。任何时刻只有一个未完成写操作。 */
public final class OutboundDispatcher {
    private final Executor executor;
    private final BridgeTransport socket;
    private final Runnable failure;
    private final Queue<BridgeEnvelope> control = new ArrayDeque<>(), responses = new ArrayDeque<>(), events = new ArrayDeque<>();
    // 聊天在事件内部优先，普通事件不能占满最后 32 个名额。
    private final Queue<BridgeEnvelope> chats = new ArrayDeque<>();
    private final Map<String, Map<String, Object>> pending = new LinkedHashMap<>();
    private final Map<String, Map<String, Object>> ready = new LinkedHashMap<>();
    private long seq, lastTick = Long.MIN_VALUE;
    private boolean writing, closed, preferState;

    public OutboundDispatcher(Executor executor, BridgeTransport socket, Runnable failure) {
        this.executor = executor;
        this.socket = socket;
        this.failure = failure;
    }

    public synchronized SendResult offer(BridgeEnvelope frame) {
        if (closed) return SendResult.OFFLINE;
        var queue = switch (frame.type()) {
            case BridgeEnvelope.TYPE_QUERY_RESULT -> responses;
            case BridgeEnvelope.TYPE_EVENT -> "chat".equals(frame.payload().get("event")) ? chats : events;
            default -> control;
        };
        if (queue == events || queue == chats) {
            if (events.size() + chats.size() >= 256 || (queue == events && events.size() >= 224))
                return SendResult.BACKPRESSURE;
        } else if (queue.size() >= 32) return SendResult.BACKPRESSURE;
        queue.add(frame);
        wake();
        return SendResult.ACCEPTED;
    }

    public synchronized boolean pending(String kind) {
        return pending.containsKey(kind) || ready.containsKey(kind);
    }

    public synchronized SendResult state(String kind, String reason, Map<String,Object> data) {
        if (closed) return SendResult.OFFLINE;
        if (kind == null || kind.isBlank() || reason == null || data == null) return SendResult.INVALID;
        if (!pending(kind) && pending.size()+ready.size() >= 64)
            return SendResult.BACKPRESSURE;
        pending.put(kind, Map.of("kind", kind, "seq", ++seq, "reason", reason, "data", data));
        return SendResult.ACCEPTED;
    }

    public synchronized boolean flush(long tick) {
        if (closed || lastTick == tick || pending.isEmpty()) return false;
        lastTick = tick;
        ready.putAll(pending);
        pending.clear();
        wake();
        return true;
    }

    private void wake() {
        if (!writing) {
            writing = true;
            executor.execute(this::writeNext);
        }
    }

    private synchronized BridgeEnvelope next() {
        if (!control.isEmpty()) return control.remove();
        if (!responses.isEmpty()) return responses.remove();
        if ((!chats.isEmpty() || !events.isEmpty()) && (!preferState || ready.isEmpty())) {
            preferState = true;
            return chats.isEmpty() ? events.remove() : chats.remove();
        }
        if (ready.isEmpty()) {
            writing = false;
            return null;
        }
        preferState = false;
        BridgeEnvelope frame;
        if (ready.size() == 1) {
            frame = BridgeEnvelope.c2s("state_report", ready.values().iterator().next());
        } else {
            var items = new ArrayList<Map<String,Object>>();
            for (var data : ready.values()) items.add(Map.of("type","state_report","payload",data));
            frame = BridgeEnvelope.c2s("batch", Map.of("items", items));
        }
        ready.clear();
        return frame;
    }

    private void writeNext() {
        try {
            var frame = next();
            if (frame == null) return;
            socket.send(frame.toJson()).orTimeout(5, TimeUnit.SECONDS).whenCompleteAsync((v, error) -> {
                if (error != null) failure.run();
                else writeNext();
            }, executor);
        } catch (RuntimeException ex) {
            failure.run();
        }
    }

    public synchronized void close() {
        closed = true;
        control.clear();
        responses.clear();
        events.clear();
        chats.clear();
        pending.clear();
        ready.clear();
    }
}
