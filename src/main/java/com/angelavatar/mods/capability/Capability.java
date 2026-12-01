package com.angelavatar.mods.capability;

import java.util.List;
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

    public int moduleId() {
        return CapabilityId.moduleId(id);
    }

    public int localSeq() {
        return CapabilityId.localSeq(id);
    }
}
