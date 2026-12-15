package com.angelavatar.mods.capability;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 能力元数据定义（全局注册一次，所有假人实例共享只读定义）。
 */
public record Capability(
        int id,
        String name,
        String description,
        CapabilityChannel channel,
        boolean interruptible,
        boolean defaultEnabled,
        int cooldownTicks,
        List<ParamSchema> paramsSchema,
        CapabilityHandler handler
) {
    public Capability {
        if (id == CapabilityId.INVALID) {
            throw new IllegalArgumentException("能力 ID 不能为无效值 0x00");
        }
        Objects.requireNonNull(name, "name 不能为空");
        if (name.isBlank() || "model".equalsIgnoreCase(name)) {
            throw new IllegalArgumentException("非法的动作原语名（不能为空或保留字 model）: " + name);
        }
        description = description == null ? "" : description;
        channel = channel == null ? CapabilityChannel.NONE : channel;
        cooldownTicks = Math.max(0, cooldownTicks);
        paramsSchema = paramsSchema == null ? List.of() : List.copyOf(paramsSchema);
        Objects.requireNonNull(handler, "handler 不能为空");
    }

    public boolean controlsLook() {
        return channel == CapabilityChannel.HEAD || handler instanceof CapabilityHandler.ControlsLook;
    }

    public int moduleId() {
        return CapabilityId.moduleId(id);
    }

    public int localSeq() {
        return CapabilityId.localSeq(id);
    }

    /**
     * 导出为面向 LLM 的紧凑 JSON Schema 描述（不含 {@code handler} 及内部调度细节，不含示例）。
     */
    public Map<String, Object> toJsonSchema() {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("name", name);
        if (!description.isEmpty()) {
            schema.put("description", handler.describe(description));
        }
        if (channel != CapabilityChannel.NONE) {
            schema.put("channel", channel.name());
            schema.put("interruptible", interruptible);
        }

        Map<String, Object> properties = new LinkedHashMap<>();
        List<String> requiredFields = new ArrayList<>();
        for (ParamSchema param : paramsSchema) {
            properties.put(param.name(), param.toJsonSchema());
            if (param.required()) {
                requiredFields.add(param.name());
            }
        }

        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("type", "object");
        parameters.put("properties", properties);
        if (!requiredFields.isEmpty()) {
            parameters.put("required", requiredFields);
        }
        schema.put("parameters", parameters);
        return schema;
    }
}
