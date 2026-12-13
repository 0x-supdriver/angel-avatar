package com.angelavatar.mods.bridge.protocol;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonSyntaxException;
import com.google.gson.reflect.TypeToken;

/**
 * v1 WebSocket 统一 JSON 信封模型与编解码工具。
 *
 * <p>格式：{@code {"v":1,"id":"...","dir":"c2s|s2c","type":"...","ts":...,"payload":{...}}}。
 */
public record BridgeEnvelope(
        int v,
        String id,
        String dir,
        String type,
        long ts,
        Map<String, Object> payload
) {
    public static final int PROTOCOL_VERSION = 1;

    public static final String DIR_C2S = "c2s";
    public static final String DIR_S2C = "s2c";

    public static final String TYPE_AUTH = "auth";
    public static final String TYPE_AUTH_RESULT = "auth_result";
    public static final String TYPE_HEARTBEAT = "heartbeat";
    public static final String TYPE_ACTION = "action";
    public static final String TYPE_STATE_REPORT = "state_report";
    public static final String TYPE_TASK_ACK = "task_ack";
    public static final String TYPE_EVENT = "event";
    public static final String TYPE_QUERY = "query";
    public static final String TYPE_QUERY_RESULT = "query_result";
    public static final String TYPE_BATCH = "batch";
    public static final String TYPE_ERROR = "error";

    private static final Set<String> VALID_DIRS = Set.of(DIR_C2S, DIR_S2C);
    private static final Set<String> VALID_TYPES = Set.of(
            TYPE_AUTH, TYPE_AUTH_RESULT, TYPE_HEARTBEAT, TYPE_ACTION,
            TYPE_STATE_REPORT, TYPE_EVENT, TYPE_QUERY, TYPE_QUERY_RESULT,
            TYPE_BATCH, TYPE_ERROR, TYPE_TASK_ACK
    );

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
    private static final java.lang.reflect.Type MAP_TYPE = new TypeToken<Map<String, Object>>() {
    }.getType();

    public static BridgeEnvelope c2s(String type, Map<String, Object> payload) {
        return make(type, DIR_C2S, payload);
    }

    public static BridgeEnvelope s2c(String type, Map<String, Object> payload) {
        return make(type, DIR_S2C, payload);
    }

    public static BridgeEnvelope make(String type, String dir, Map<String, Object> payload) {
        if (!VALID_TYPES.contains(type)) {
            throw new IllegalArgumentException("不支持的消息类型: " + type);
        }
        if (!VALID_DIRS.contains(dir)) {
            throw new IllegalArgumentException("不支持的消息方向: " + dir);
        }
        return new BridgeEnvelope(
                PROTOCOL_VERSION,
                UUID.randomUUID().toString().replace("-", ""),
                dir,
                type,
                System.currentTimeMillis(),
                payload == null ? Map.of() : payload
        );
    }

    public String toJson() {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("v", v);
        root.put("id", id);
        root.put("dir", dir);
        root.put("type", type);
        root.put("ts", ts);
        root.put("payload", payload == null ? Map.of() : payload);
        return GSON.toJson(root);
    }

    public static BridgeEnvelope parse(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("信封内容为空");
        }
        JsonElement el;
        try {
            el = JsonParser.parseString(raw);
        } catch (JsonSyntaxException e) {
            throw new IllegalArgumentException("JSON 解析失败: " + e.getMessage(), e);
        }
        if (!el.isJsonObject()) {
            throw new IllegalArgumentException("信封必须为 JSON 对象");
        }
        JsonObject obj = el.getAsJsonObject();

        int v = obj.has("v") && obj.get("v").isJsonPrimitive() ? obj.get("v").getAsInt() : -1;
        if (v != PROTOCOL_VERSION) {
            throw new IllegalArgumentException("不支持的协议版本: " + v);
        }

        String id = obj.has("id") && !obj.get("id").isJsonNull() ? obj.get("id").getAsString().trim() : "";
        if (id.isEmpty()) {
            throw new IllegalArgumentException("信封缺少非空 id");
        }

        String dir = obj.has("dir") && !obj.get("dir").isJsonNull() ? obj.get("dir").getAsString().trim() : DIR_S2C;
        if (!VALID_DIRS.contains(dir)) {
            throw new IllegalArgumentException("非法方向 dir: " + dir);
        }

        String type = obj.has("type") && !obj.get("type").isJsonNull() ? obj.get("type").getAsString().trim() : "";
        if (!VALID_TYPES.contains(type)) {
            throw new IllegalArgumentException("未知消息类型 type: " + type);
        }

        long ts = obj.has("ts") && obj.get("ts").isJsonPrimitive()
                ? obj.get("ts").getAsLong()
                : System.currentTimeMillis();

        Map<String, Object> payloadMap = Map.of();
        if (obj.has("payload") && !obj.get("payload").isJsonNull()) {
            if (!obj.get("payload").isJsonObject()) {
                throw new IllegalArgumentException("payload 必须为 JSON 对象");
            }
            payloadMap = GSON.fromJson(obj.get("payload"), MAP_TYPE);
            if (payloadMap == null) {
                payloadMap = Map.of();
            }
        }
        return new BridgeEnvelope(v, id, dir, type, ts, payloadMap);
    }
}
