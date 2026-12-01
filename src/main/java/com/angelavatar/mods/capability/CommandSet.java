package com.angelavatar.mods.capability;

import java.util.Collections;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalInt;

/**
 * 指令集：内存中维护 {@code 动作原语 -> capability_id} 的映射表。
 *
 * <p>每个假人实例在创建时从全局模板拷贝一份私有实例，互不影响。
 */
public final class CommandSet {

    private final Map<String, Integer> actionToCapabilityId = new HashMap<>();

    public CommandSet() {
    }

    public CommandSet(Map<String, Integer> initialMappings) {
        if (initialMappings != null) {
            initialMappings.forEach(this::bind);
        }
    }

    /** 拷贝一份独立的实例私有指令集。 */
    public CommandSet copy() {
        return new CommandSet(this.actionToCapabilityId);
    }

    public void bind(String action, int capabilityId) {
        if (action == null || action.isBlank() || "model".equalsIgnoreCase(action)) {
            throw new IllegalArgumentException("非法的动作原语名: " + action);
        }
        if (capabilityId == CapabilityId.INVALID) {
            throw new IllegalArgumentException("不能绑定无效能力 ID: 0x00");
        }
        actionToCapabilityId.put(normalize(action), capabilityId);
    }

    public boolean unbind(String action) {
        if (action == null) {
            return false;
        }
        return actionToCapabilityId.remove(normalize(action)) != null;
    }

    public OptionalInt resolve(String action) {
        if (action == null) {
            return OptionalInt.empty();
        }
        Integer id = actionToCapabilityId.get(normalize(action));
        return id == null ? OptionalInt.empty() : OptionalInt.of(id);
    }

    public boolean contains(String action) {
        return action != null && actionToCapabilityId.containsKey(normalize(action));
    }

    public Map<String, Integer> asMap() {
        return Collections.unmodifiableMap(actionToCapabilityId);
    }

    private static String normalize(String action) {
        return action.trim().toLowerCase(Locale.ROOT);
    }
}
