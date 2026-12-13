package com.angelavatar.mods.capability;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 能力在单个假人实例上的维护条目。
 */
public final class CapabilityEntry {

    public enum State {
        IDLE,
        RUNNING,
        COOLDOWN,
        DISABLED,
        ERROR
    }

    private final int capabilityId;
    private final Runnable changed;
    private boolean enabled;
    private State state;
    private long cooldownUntilTick;
    private UUID activeTaskUuid;
    private String lastError;

    public CapabilityEntry(int capabilityId, boolean defaultEnabled) {
        this(capabilityId, defaultEnabled, () -> {});
    }

    CapabilityEntry(int capabilityId, boolean defaultEnabled, Runnable changed) {
        this.changed = changed;
        this.capabilityId = capabilityId;
        this.enabled = defaultEnabled;
        this.state = defaultEnabled ? State.IDLE : State.DISABLED;
        this.cooldownUntilTick = 0L;
        this.activeTaskUuid = null;
        this.lastError = "";
    }

    public int capabilityId() {
        return capabilityId;
    }

    public boolean enabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        if (!enabled && state == State.COOLDOWN) changed.run();
        this.enabled = enabled;
        if (!enabled) {
            this.state = State.DISABLED;
            this.activeTaskUuid = null;
        } else if (this.state == State.DISABLED) {
            this.state = State.IDLE;
        }
    }

    public State state() {
        return state;
    }

    public void setState(State state) {
        if (this.state != state && (state == State.COOLDOWN || this.state == State.COOLDOWN)) changed.run();
        this.state = state;
    }

    public long cooldownUntilTick() {
        return cooldownUntilTick;
    }

    public void setCooldownUntilTick(long cooldownUntilTick) {
        this.cooldownUntilTick = Math.max(0L, cooldownUntilTick);
    }

    public UUID activeTaskUuid() {
        return activeTaskUuid;
    }

    public void setActiveTaskUuid(UUID activeTaskUuid) {
        this.activeTaskUuid = activeTaskUuid;
    }

    public String lastError() {
        return lastError;
    }

    public void setLastError(String lastError) {
        this.lastError = lastError == null ? "" : lastError;
    }

    /** 刷新冷却状态：若冷却已到期则恢复为 IDLE。 */
    public void refreshCooldown(long currentTick) {
        if (enabled && state == State.COOLDOWN && currentTick >= cooldownUntilTick) {
            setState(State.IDLE);
            cooldownUntilTick = 0L;
        }
    }

    public Map<String, Object> toSnapshot(long currentTick) {
        refreshCooldown(currentTick);
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("capability_id", CapabilityId.formatHex(capabilityId));
        map.put("enabled", enabled);
        map.put("state", state.name());
        map.put("cooldown_remaining_ticks", Math.max(0L, cooldownUntilTick - currentTick));
        map.put("active_task_uuid", activeTaskUuid == null ? "" : activeTaskUuid.toString());
        if (!lastError.isEmpty()) {
            map.put("last_error", lastError);
        }
        return map;
    }
}
