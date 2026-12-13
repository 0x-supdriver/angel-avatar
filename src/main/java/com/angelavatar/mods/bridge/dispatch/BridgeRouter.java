package com.angelavatar.mods.bridge.dispatch;

import java.util.*;
import com.angelavatar.mods.bridge.*;
import com.angelavatar.mods.bridge.protocol.BridgeEnvelope;
import com.angelavatar.mods.capability.Task;

public final class BridgeRouter {
    private BridgeRouter() {}

    public static BridgeEnvelope decode(String raw) {
        if (exceedsMaxDepth(raw, 32)) throw new IllegalArgumentException("JSON too deep");
        var frame = BridgeEnvelope.parse(raw);
        return BridgeEnvelope.DIR_S2C.equals(frame.dir()) ? frame : null;
    }

    @SuppressWarnings("unchecked")
    public static List<IncomingTask> tasks(BridgeEnvelope frame) {
        if (!(frame.payload().get("tasks") instanceof List<?> list) || list.size() > 16) return List.of();
        var tasks = new ArrayList<IncomingTask>(list.size());
        for (int i = 0; i < list.size(); i++) {
            var source = new Task.Source(frame.id(), i);
            Map<?, ?> item = list.get(i) instanceof Map<?, ?> map ? map : Map.of();
            String action = item.get("action") instanceof String name ? name.trim() : "";
            String error = null;
            if (action.isEmpty()) {
                error = "缺少有效动作名";
            } else if (item.containsKey("start_time") || item.containsKey("end_time") || item.containsKey("timeout_ticks")) {
                error = "已移除任务时间调度，请在插件侧定时投递";
            } else if (item.containsKey("args") && !(item.get("args") instanceof Map<?, ?>)) {
                error = "args 必须为对象";
            }
            var args = item.get("args") instanceof Map<?, ?> raw ? (Map<String, Object>) raw : Map.<String, Object>of();
            tasks.add(new IncomingTask(action, args, source, error));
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
