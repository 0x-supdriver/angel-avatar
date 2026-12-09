package com.angelavatar.mods.capability;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

/**
 * 单个假人实例 1:1 私有持有的能力集。
 *
 * <p>初始化时从 {@link CapabilityRegistry} 克隆条目状态与私有 {@link CommandSet}，
 * 负责实例级的启用/禁用、冷却与状态维护、以及指令路由执行。
 */
public final class CapabilitySet {

    private static final Gson COMPACT_GSON = new GsonBuilder().disableHtmlEscaping().create();

    private final String ownerPlayerId;
    private final CapabilityRegistry registry;
    private final Map<Integer, CapabilityEntry> entries = new LinkedHashMap<>();
    private final CommandSet commandSet;
    private final RuntimeContext runtime = new RuntimeContext();

    public CapabilitySet(String ownerPlayerId, CapabilityRegistry registry) {
        this.ownerPlayerId = ownerPlayerId;
        this.registry = registry;
        this.commandSet = registry.createDefaultCommandSet();
        for (Capability cap : registry.all()) {
            entries.put(cap.id(), new CapabilityEntry(cap.id(), cap.defaultEnabled()));
        }
    }

    public String ownerPlayerId() {
        return ownerPlayerId;
    }

    public CapabilityRegistry registry() {
        return registry;
    }

    public CommandSet commandSet() {
        return commandSet;
    }

    public RuntimeContext runtime() {
        return runtime;
    }

    /** 注册任务结束事件统一监听器（透传至底层 {@link RuntimeContext}）。 */
    public void setTaskFinishListener(TaskFinishListener listener) {
        this.runtime.setTaskFinishListener(listener);
    }

    public Optional<CapabilityEntry> entry(int capabilityId) {
        return Optional.ofNullable(entries.get(capabilityId));
    }

    public Map<Integer, CapabilityEntry> entries() {
        return Collections.unmodifiableMap(entries);
    }

    /** 按动作原语执行能力（使用默认 startTime=0, endTime=0）。 */
    public CapabilityResult executeByAction(String action, Map<String, Object> rawArgs, AvatarRuntimeContext ctx) {
        OptionalInt resolved = commandSet.resolve(action);
        if (resolved.isEmpty()) {
            return CapabilityResult.rejected("假人 " + ownerPlayerId + " 未注册动作原语: " + action);
        }
        return execute(resolved.getAsInt(), rawArgs, ctx, 0L, 0L);
    }

    /** 按能力 ID 执行能力。 */
    public CapabilityResult execute(int capabilityId, Map<String, Object> rawArgs,
                                    AvatarRuntimeContext ctx, long startTime, long endTime) {
        Capability cap = registry.findById(capabilityId).orElse(null);
        CapabilityEntry entry = entries.get(capabilityId);
        if (cap == null || entry == null) {
            return CapabilityResult.rejected("未找到能力: " + CapabilityId.formatHex(capabilityId));
        }

        long now = ctx.gameTime();
        entry.refreshCooldown(now);

        if (!entry.enabled()) {
            return CapabilityResult.rejected("能力 " + cap.name() + " 已禁用。");
        }

        Map<String, Object> normalizedArgs;
        try {
            normalizedArgs = ParamSchema.validateAndNormalize(cap.paramsSchema(), rawArgs);
        } catch (IllegalArgumentException e) {
            return CapabilityResult.rejected("参数校验失败: " + e.getMessage());
        }

        // 支持通过通用参数 queue / preempt 控制同通道冲突时是抢占还是进入等待队列顺序执行
        boolean preempt = cap.interruptible();
        if (parseOptionalBool(normalizedArgs.get("queue")) == Boolean.TRUE) {
            preempt = false;
        } else {
            Boolean explicitPreempt = parseOptionalBool(normalizedArgs.get("preempt"));
            if (explicitPreempt != null) {
                preempt = explicitPreempt;
            }
        }

        // 支持通过通用参数 start_time / end_time / timeout_ticks 指定时间窗
        long resolvedStart = startTime;
        long resolvedEnd = endTime;
        if (resolvedStart == 0L && normalizedArgs.get("start_time") instanceof Number n) {
            resolvedStart = n.longValue();
        }
        if (resolvedEnd == 0L) {
            if (normalizedArgs.get("end_time") instanceof Number n) {
                resolvedEnd = n.longValue();
            } else if (normalizedArgs.get("timeout_ticks") instanceof Number n && n.longValue() > 0) {
                resolvedEnd = now + n.longValue();
            }
        }
        // 时间窗钳制在今天 1 小时内，避免远未来/远古 tick 让任务永不生效或永不结束（N19）
        long latestAllowed = now + ParamSchema.MAX_SCHEDULE_AHEAD_TICKS;
        if (resolvedStart != 0L) {
            resolvedStart = Math.max(now, Math.min(resolvedStart, latestAllowed));
        }
        if (resolvedEnd != 0L) {
            resolvedEnd = Math.max(now, Math.min(resolvedEnd, latestAllowed));
        }

        if (entry.state() == CapabilityEntry.State.COOLDOWN) {
            if (!preempt) {
                Task queued = new Task(capabilityId, normalizedArgs, resolvedStart, resolvedEnd, false);
                if (!runtime.enqueue(queued)) {
                    return CapabilityResult.rejected("任务队列已满（上限 64），能力 " + cap.name() + " 冷却中，请稍后重试。");
                }
                long remain = Math.max(1L, entry.cooldownUntilTick() - now);
                return CapabilityResult.accepted(queued.uuid(),
                        "能力 " + cap.name() + " 冷却中（剩余 " + remain + " tick），已按顺序入队等待冷却结束执行。");
            }
            long remain = Math.max(1L, entry.cooldownUntilTick() - now);
            return CapabilityResult.rejected("能力 " + cap.name() + " 冷却中，剩余 " + remain + " tick。");
        }

        Task task = new Task(capabilityId, normalizedArgs, resolvedStart, resolvedEnd, preempt);
        return runtime.submit(cap, task, this, ctx);
    }

    private static Boolean parseOptionalBool(Object raw) {
        if (raw instanceof Boolean b) {
            return b;
        }
        if (raw instanceof String s) {
            if ("true".equalsIgnoreCase(s.trim())) {
                return Boolean.TRUE;
            }
            if ("false".equalsIgnoreCase(s.trim())) {
                return Boolean.FALSE;
            }
        }
        return null;
    }

    /** 中止指定动作原语正在运行或排队中的任务。 */
    public CapabilityResult stopByAction(String action, AvatarRuntimeContext ctx) {
        OptionalInt resolved = commandSet.resolve(action);
        if (resolved.isEmpty()) {
            return CapabilityResult.rejected("假人 " + ownerPlayerId + " 未注册动作原语: " + action);
        }
        int id = resolved.getAsInt();
        int stopped = runtime.stopByCapability(id, this, ctx);
        if (stopped == 0) {
            return CapabilityResult.success("能力 " + action + " 当前没有运行或排队中的任务。");
        }
        return CapabilityResult.cancelled(null, "已中止能力 " + action + " 的 " + stopped + " 个任务。");
    }

    /** 启用或禁用单项能力；禁用时自动中止其进行中的任务。 */
    public CapabilityResult setEnabledByAction(String action, boolean enabled, AvatarRuntimeContext ctx) {
        OptionalInt resolved = commandSet.resolve(action);
        if (resolved.isEmpty()) {
            return CapabilityResult.rejected("假人 " + ownerPlayerId + " 未注册动作原语: " + action);
        }
        int id = resolved.getAsInt();
        CapabilityEntry entry = entries.get(id);
        if (entry == null) {
            return CapabilityResult.rejected("未找到能力条目: " + action);
        }
        if (!enabled) {
            runtime.stopByCapability(id, this, ctx);
        }
        entry.setEnabled(enabled);
        return CapabilityResult.success("已" + (enabled ? "启用" : "禁用") + "假人 " + ownerPlayerId + " 的能力 " + action + "。");
    }

    /** 按高 4 位子模块码段批量启用/禁用能力。 */
    public int setModuleEnabled(int moduleId, boolean enabled, AvatarRuntimeContext ctx) {
        int count = 0;
        for (CapabilityEntry entry : entries.values()) {
            if (CapabilityId.moduleId(entry.capabilityId()) == moduleId) {
                if (!enabled) {
                    runtime.stopByCapability(entry.capabilityId(), this, ctx);
                }
                entry.setEnabled(enabled);
                count++;
            }
        }
        return count;
    }

    /** 查询单项能力状态。 */
    public CapabilityResult statusByAction(String action, long currentTick) {
        OptionalInt resolved = commandSet.resolve(action);
        if (resolved.isEmpty()) {
            return CapabilityResult.rejected("假人 " + ownerPlayerId + " 未注册动作原语: " + action);
        }
        int id = resolved.getAsInt();
        Capability cap = registry.findById(id).orElse(null);
        CapabilityEntry entry = entries.get(id);
        if (cap == null || entry == null) {
            return CapabilityResult.rejected("未找到能力条目: " + action);
        }
        Map<String, Object> snap = entry.toSnapshot(currentTick);
        snap.put("action", cap.name());
        snap.put("channel", cap.channel().name());
        String summary = String.format("%s [%s] enabled=%s state=%s",
                cap.name(), CapabilityId.formatHex(id), entry.enabled(), entry.state());
        return CapabilityResult.success(summary, snap);
    }

    /** 获取整个能力集的状态快照（供调试或后续上报）。 */
    public Map<String, Object> statusSnapshot(long currentTick) {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("player_id", ownerPlayerId);
        snapshot.put("running_tasks", runtime.currentTasks().size());
        snapshot.put("queued_tasks", runtime.taskQueue().size());
        Map<String, Object> caps = new LinkedHashMap<>();
        for (Capability cap : registry.all()) {
            if (cap.channel() == CapabilityChannel.IDLE) {
                continue; // 待机小动作仅由本地空闲驱动，不占用 LLM 能力清单 token
            }
            CapabilityEntry entry = entries.get(cap.id());
            if (entry != null) {
                caps.put(cap.name(), entry.toSnapshot(currentTick));
            }
        }
        snapshot.put("capabilities", caps);
        return snapshot;
    }

    /**
     * 导出当前假人所有已启用能力的紧凑 JSON Schema 结构（面向 LLM 生成任务队列）。
     *
     * <p>不含 {@code handler}，不导出被禁用或未绑定指令集的能力，不附加示例以控制上下文 token。
     */
    public Map<String, Object> exportEnabledJsonSchema() {
        List<Map<String, Object>> enabledCaps = new ArrayList<>();
        for (Capability cap : registry.all()) {
            if (cap.channel() == CapabilityChannel.IDLE) {
                continue; // 待机小动作仅由本地空闲驱动，不占用 LLM 能力清单 token
            }
            CapabilityEntry entry = entries.get(cap.id());
            if (entry == null || !entry.enabled() || !commandSet.contains(cap.name())) {
                continue;
            }
            enabledCaps.add(cap.toJsonSchema());
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("player_id", ownerPlayerId);
        payload.put("task_queue_format", "{\"tasks\":[{\"action\":\"<name>\",\"args\":{\"queue\":true},\"start_time\":0,\"end_time\":0}]}");
        payload.put("scheduling_hint",
                "同通道默认按 interruptible 抢占执行，连续提交同通道动作（如连发多个 attack）会直接打断前一个任务。"
                        + "如需先后顺序执行，请在 args 中传 queue=true（或 preempt=false）加入等待队列；"
                        + "清理多只怪时也可直接调用 frenzy_attack（疯狗攻击）无差别连斩。");
        payload.put("capabilities", enabledCaps);
        return payload;
    }

    /**
     * 生成面向 LLM 的紧凑 JSON Schema 字符串（单行无缩进，不含被禁用能力与示例）。
     */
    public String formatEnabledJsonSchema() {
        return COMPACT_GSON.toJson(exportEnabledJsonSchema());
    }

    /**
     * 导出面向 LLM 的运行时状态（任务队列能力名与时序 + 完成态队列 + 仅在存在时附带冷却信息，不重复能力定义）。
     */
    public Map<String, Object> exportRuntimeStateForModel(long currentTick) {
        return exportRuntimeStateForModel(currentTick, false);
    }

    /**
     * 导出面向 LLM 的运行时状态；{@code drainDone=true} 时消费清空完成态任务队列，避免重复上报。
     */
    public Map<String, Object> exportRuntimeStateForModel(long currentTick, boolean drainDone) {
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("player_id", ownerPlayerId);
        state.putAll(runtime.exportStateForModel(registry, currentTick, drainDone));

        Map<String, Long> cooldowns = new LinkedHashMap<>();
        for (Capability cap : registry.all()) {
            if (cap.channel() == CapabilityChannel.IDLE) {
                continue; // 待机小动作仅由本地空闲驱动，不占用 LLM 能力清单 token
            }
            CapabilityEntry entry = entries.get(cap.id());
            if (entry == null || !entry.enabled()) {
                continue;
            }
            entry.refreshCooldown(currentTick);
            if (entry.state() == CapabilityEntry.State.COOLDOWN) {
                long remain = entry.cooldownUntilTick() - currentTick;
                if (remain > 0L) {
                    cooldowns.put(cap.name(), remain);
                }
            }
        }
        if (!cooldowns.isEmpty()) {
            state.put("cooldowns", cooldowns);
        }
        return state;
    }

    /** 生成面向 LLM 的运行时状态紧凑单行 JSON 字符串（默认不清空完成态队列）。 */
    public String formatRuntimeStateForModel(long currentTick) {
        return formatRuntimeStateForModel(currentTick, false);
    }

    /** 生成面向 LLM 的运行时状态紧凑单行 JSON；{@code drainDone=true} 时同时清空完成态队列。 */
    public String formatRuntimeStateForModel(long currentTick, boolean drainDone) {
        return COMPACT_GSON.toJson(exportRuntimeStateForModel(currentTick, drainDone));
    }

    /** 在假人主线程 tick 中调用，推进任务并刷新冷却。 */
    public void tick(long gameTime, AvatarRuntimeContext ctx) {
        for (CapabilityEntry entry : entries.values()) {
            entry.refreshCooldown(gameTime);
        }
        runtime.tick(gameTime, this, ctx);
    }
}
