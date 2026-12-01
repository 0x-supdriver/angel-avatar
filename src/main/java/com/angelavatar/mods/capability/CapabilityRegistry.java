package com.angelavatar.mods.capability;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * 全局能力注册表（服务端单例母版）。
 *
 * <p>各能力子模块在初始化阶段向此注册表登记能力；每个假人实例创建时由此初始化私有 {@link CapabilitySet} 与 {@link CommandSet}。
 */
public final class CapabilityRegistry {

    private static final CapabilityRegistry GLOBAL = new CapabilityRegistry();

    private final Map<Integer, Capability> byId = new LinkedHashMap<>();
    private final Map<String, Integer> byName = new LinkedHashMap<>();

    public CapabilityRegistry() {
    }

    public static CapabilityRegistry global() {
        return GLOBAL;
    }

    public synchronized void register(Capability capability) {
        String key = capability.name().trim().toLowerCase(Locale.ROOT);
        if (byId.containsKey(capability.id())) {
            throw new IllegalStateException("能力 ID 重复注册: " + CapabilityId.formatHex(capability.id()));
        }
        if (byName.containsKey(key)) {
            throw new IllegalStateException("动作原语名重复注册: " + key);
        }
        byId.put(capability.id(), capability);
        byName.put(key, capability.id());
    }

    public synchronized Optional<Capability> findById(int capabilityId) {
        return Optional.ofNullable(byId.get(capabilityId));
    }

    public synchronized Optional<Capability> findByName(String actionName) {
        if (actionName == null) {
            return Optional.empty();
        }
        Integer id = byName.get(actionName.trim().toLowerCase(Locale.ROOT));
        return id == null ? Optional.empty() : Optional.ofNullable(byId.get(id));
    }

    public synchronized Collection<Capability> all() {
        return Collections.unmodifiableCollection(byId.values());
    }

    public synchronized int size() {
        return byId.size();
    }

    /** 拷贝生成一份默认指令集模板。 */
    public synchronized CommandSet createDefaultCommandSet() {
        return new CommandSet(byName);
    }

    /** 清空注册表（仅用于测试隔离或重载）。 */
    public synchronized void clear() {
        byId.clear();
        byName.clear();
    }
}
