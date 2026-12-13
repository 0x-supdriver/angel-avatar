package com.angelavatar.mods.bridge.dispatch;

import java.util.*;
import com.angelavatar.mods.bridge.*;
import com.angelavatar.mods.bridge.protocol.BridgeEnvelope;

public final class BridgeRouter {
    private BridgeRouter() {}

    public static BridgeEnvelope decode(String raw) {
        if (exceedsMaxDepth(raw, 32)) throw new IllegalArgumentException("JSON too deep");
        var frame = BridgeEnvelope.parse(raw);
        return BridgeEnvelope.DIR_S2C.equals(frame.dir()) ? frame : null;
    }

    @SuppressWarnings("unchecked")
    public static List<IncomingTask> tasks(Map<String, Object> payload) {
        if (!(payload.get("tasks") instanceof List<?> list) || list.size() > 16) return List.of();
        var tasks = new ArrayList<IncomingTask>();
        for (var item : list) {
            if (item instanceof Map<?, ?> map) {
                var task = parseSingleTask((Map<String, Object>) map);
                if (task != null) tasks.add(task);
            }
        }
        return tasks;
    }

    @SuppressWarnings("unchecked")
    public static BridgeEnvelope query(String id, BridgeEnvelope frame, QueryHandler handler) {
        var payload = frame.payload();
        String target = Objects.toString(payload.get("target"), "").trim();
        var params = payload.get("params") instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.<String,Object>of();
        Map<String, Object> result = new LinkedHashMap<>();
        try {
            result.putAll(handler.handle(id, target, params));
        } catch (RuntimeException error) {
            result.put("ok", false);
            result.put("error", "query_failed");
        }
        result.put("target", target);
        result.put("request_id", Objects.toString(payload.get("request_id"), frame.id()));
        return BridgeEnvelope.c2s(BridgeEnvelope.TYPE_QUERY_RESULT, result);
    }

    @SuppressWarnings("unchecked")
    private static IncomingTask parseSingleTask(Map<String, Object> map) {
        Object actionObj = map.get("action");
        if (actionObj == null) {
            return null;
        }
        String action = actionObj.toString().trim();
        if (action.isEmpty()) {
            return null;
        }
        Map<String, Object> args = Map.of();
        Object argsObj = map.get("args");
        if (argsObj instanceof Map<?, ?> rawArgs) {
            args = new LinkedHashMap<>((Map<String, Object>) rawArgs);
        }
        long startTime = toLong(map.get("start_time"));
        long endTime = toLong(map.get("end_time"));
        return new IncomingTask(action, args, startTime, endTime);
    }

    private static long toLong(Object val) {
        return val instanceof Number n ? n.longValue() : 0L;
    }

    private static boolean exceedsMaxDepth(String raw, int maxDepth) {
        int depth = 0;
        boolean inString = false;
        boolean escaped = false;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (inString) {
                if (escaped) {
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    inString = false;
                }
                continue;
            }
            if (c == '"') {
                inString = true;
            } else if (c == '{' || c == '[') {
                depth++;
                if (depth > maxDepth) {
                    return true;
                }
            } else if (c == '}' || c == ']') {
                depth--;
            }
        }
        return false;
    }
}
