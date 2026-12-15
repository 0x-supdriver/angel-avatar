package com.angelavatar.mods.bridge.telemetry;

import com.angelavatar.mods.bridge.BridgeManager;

import java.util.HashMap;
import com.angelavatar.mods.bridge.SendResult;
import java.util.Map;

import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;

import com.angelavatar.mods.capability.CapabilitySet;
import com.angelavatar.mods.config.CollectorPolicy;
import com.angelavatar.mods.config.TelemetryConfig;
import com.angelavatar.mods.entity.AngelFakePlayer;

/** 单个连接的状态采集。任务队列每 tick 检查版本号，变化时才构造快照。 */
final class StateSync {
    final EntitySync entities = new EntitySync();
    private final Channel runtime = new Channel();
    private CapabilitySet owner;
    private long revision = -1;
    private final Map<String, Channel> channels = new HashMap<>();
    private Object vehicle;
    private Object dimension;
    private long nextPose;
    private static final EquipmentSlot[] WORN = {EquipmentSlot.HEAD, EquipmentSlot.CHEST,
            EquipmentSlot.LEGS, EquipmentSlot.FEET, EquipmentSlot.OFFHAND};
    private final ItemStack[] slots = new ItemStack[36 + WORN.length];
    private int selected;
    private TelemetryCollectors.Vitals vitals;
    private int returning;
    private boolean teleported;

    void markTeleported() {
        teleported = true;
        entities.invalidate();
    }

    void tick(AngelFakePlayer fake, long tick, TelemetryConfig config) {
        boolean forcePose = teleported || vehicle != fake.getVehicle() || dimension != fake.level().dimension();
        vehicle = fake.getVehicle();
        dimension = fake.level().dimension();
        teleported = false;
        if (forcePose || tick >= nextPose) {
            check(fake, tick, config, "pose", forcePose);
            nextPose = tick + 2;
        }
        check(fake, tick, config, "vitals", false);
        check(fake, tick, config, "world_env", false);

        checkEquipment(fake, tick, config);

        entities.tick(fake, tick, config.policy("entities"));

        var set = fake.getCapabilitySet();
        var policy = config.policy("runtime");
        boolean replaced = owner != set;
        boolean baseline = replaced || runtime.needsCheck(tick, policy);
        if (!runtime.ready(tick, policy, replaced)) return;
        long current = set.runtime().revision();
        if (!baseline && current == revision) return;
        String reason = runtime.evaluate(tick, current, replaced);
        if (reason != null) {
            var data = set.exportRuntimeStateForModel(fake.level().getGameTime());
            data.put("display_name", fake.getDisplayName().getString());
            runtime.submitted(BridgeManager.sendStateReport(fake.getPlayerId(), "runtime", reason, data));
            owner = set;
            revision = current;
        }
    }

    // 同步槽位按原版 ItemStack 比较，原地修改数量、耐久等也能在当 tick 检出。
    private void checkEquipment(AngelFakePlayer fake, long tick, TelemetryConfig config) {
        if (!enabled(config.policy("hands")) && !enabled(config.policy("hotbar"))
                && !enabled(config.policy("inventory"))) {
            channels.remove("hands");
            channels.remove("hotbar");
            channels.remove("inventory");
            return;
        }
        if (fake.isPreviewingHand()) return;
        var inv = fake.getInventory();
        boolean hands = selected != inv.getSelectedSlot();
        selected = inv.getSelectedSlot();
        boolean hotbar = hands;
        boolean inventory = false;
        for (int i = 0; i < slots.length; i++) {
            ItemStack current = i < 36 ? inv.getItem(i) : fake.getItemBySlot(WORN[i - 36]);
            if (slots[i] != null && ItemStack.matches(slots[i], current)) continue;
            slots[i] = current.copy();
            inventory = true;
            hotbar |= i < 9;
            hands |= i == selected || i == slots.length - 1;
        }
        // 两份快照共用一次三叉戟搜索，飞行状态每秒复核。
        if ((hands || tick % 20 == 0) && (enabled(config.policy("hands")) || enabled(config.policy("hotbar")))) {
            int count = TelemetryCollectors.countReturningLoyaltyTridents(fake);
            hands |= count != returning;
            hotbar |= count != returning;
            returning = count;
        }
        checkEquipmentKind(fake, tick, config, "hands", hands);
        checkEquipmentKind(fake, tick, config, "hotbar", hotbar);
        checkEquipmentKind(fake, tick, config, "inventory", inventory);
    }

    private void checkEquipmentKind(AngelFakePlayer fake, long tick, TelemetryConfig config,
                                    String kind, boolean dirty) {
        var channel = channels.get(kind);
        if (dirty || channel == null || channel.needsCheck(tick, config.policy(kind))) {
            check(fake, tick, config, kind, false);
        }
    }


    private static boolean enabled(CollectorPolicy policy) {
        return policy.periodic() || policy.onChange();
    }

    private void check(AngelFakePlayer fake, long tick, TelemetryConfig config,
                       String kind, boolean force) {
        var policy = config.policy(kind);
        var channel = channels.computeIfAbsent(kind, ignored -> new Channel());
        if (!channel.ready(tick, policy, force)) return;
        if ("vitals".equals(kind)) {
            vitals = TelemetryCollectors.Vitals.read(fake, vitals);
            String reason = channel.evaluate(tick, vitals, force);
            if (reason != null) {
                channel.submitted(BridgeManager.sendStateReport(fake.getPlayerId(), kind, reason, vitals.snapshot()));
            }
            return;
        }
        if ("world_env".equals(kind)) {
            var environment = TelemetryCollectors.environment(fake);
            String reason = channel.evaluate(tick, environment, force);
            if (reason != null) {
                channel.submitted(BridgeManager.sendStateReport(fake.getPlayerId(), kind, reason, environment.snapshot(fake.level())));
            }
            return;
        }
        var data = switch (kind) {
            case "hands" -> TelemetryCollectors.collectHands(fake, returning);
            case "hotbar" -> TelemetryCollectors.collectHotbar(fake, returning);
            case "pose" -> TelemetryCollectors.collectPose(fake);
            case "inventory" -> TelemetryCollectors.collectInventory(fake);
            default -> throw new IllegalArgumentException("未知状态类型 " + kind);
        };
        String reason = channel.evaluate(tick, data, force);
        if (reason != null) {
            channel.submitted(BridgeManager.sendStateReport(fake.getPlayerId(), kind, reason, data));
        }
    }

    /** 周期校准独立计时。变化窗口从首次变脏起算，持续变化不会无限推迟刷新。 */
    static final class Channel {
        private CollectorPolicy policy;
        private Object previous;
        private long periodicAt;
        private long dirtySince = -1;

        void submitted(SendResult result) {
            // 未被网络层接管，下次检查必须重新建立基线。
            if (result != SendResult.ACCEPTED) policy = null;
        }

        boolean needsCheck(long tick, CollectorPolicy next) {
            return !next.equals(policy) || dirtySince >= 0 || (next.periodic() && tick >= periodicAt);
        }

        boolean ready(long tick, CollectorPolicy next, boolean force) {
            if (!next.equals(policy)) {
                policy = next;
                previous = null;
                dirtySince = -1;
                periodicAt = tick;
            }
            return enabled(next) && (force || next.onChange() || tick >= periodicAt);
        }

        String evaluate(long tick, Object data, boolean force) {
            boolean periodic = policy.periodic() && tick >= periodicAt;
            if (!force && !periodic) {
                if (!policy.onChange() || data.equals(previous)) {
                    dirtySince = -1;
                    return null;
                }
                if (dirtySince < 0) dirtySince = tick;
                if (previous != null && tick - dirtySince < policy.debounceTicks()) return null;
            }
            if (periodic) periodicAt = tick + policy.intervalTicks();
            previous = data;
            dirtySince = -1;
            return periodic ? "periodic" : "change";
        }
    }
}
