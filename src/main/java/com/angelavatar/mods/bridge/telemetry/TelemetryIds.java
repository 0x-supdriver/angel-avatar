package com.angelavatar.mods.bridge.telemetry;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.EntityType;

/**
 * 上报名称规范化：原版（{@code minecraft:} 命名空间）只保留路径，模组 id 保留完整命名空间。
 *
 * <p>例：{@code minecraft:zombie -> zombie}，{@code mymod:zombie -> mymod:zombie}。
 */
public final class TelemetryIds {

    private static final String VANILLA_PREFIX = "minecraft:";

    private TelemetryIds() {
    }

    /** 字符串形式规范化（模组/未知来源的字符串保持原样）。 */
    public static String strip(String id) {
        if (id == null) {
            return null;
        }
        return id.startsWith(VANILLA_PREFIX) ? id.substring(VANILLA_PREFIX.length()) : id;
    }

    public static String of(Identifier id) {
        if (id == null) {
            return null;
        }
        return "minecraft".equals(id.getNamespace()) ? id.getPath() : id.toString();
    }

    public static String of(EntityType<?> type) {
        return type == null ? null : of(BuiltInRegistries.ENTITY_TYPE.getKey(type));
    }
}
