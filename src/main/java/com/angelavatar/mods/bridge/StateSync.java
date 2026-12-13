package com.angelavatar.mods.bridge;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;

import com.angelavatar.mods.config.CollectorPolicy;
import com.angelavatar.mods.config.TelemetryConfig;
import com.angelavatar.mods.entity.AngelFakePlayer;

/** 单个连接的状态采集。原版状态按类别检查，模组专有数据沿用原有策略。 */
final class StateSync {
    private final TelemetryScheduler custom = new TelemetryScheduler();
    private final Map<String, Channel> channels = new HashMap<>();
    private Object vehicle;
    private Object dimension;
    private long nextPose;
    private static final EquipmentSlot[] WORN = {EquipmentSlot.HEAD, EquipmentSlot.CHEST,
            EquipmentSlot.LEGS, EquipmentSlot.FEET, EquipmentSlot.OFFHAND};
    private final ItemStack[] slots = new ItemStack[36 + WORN.length];
    private int selected;
    private int returning;
    private boolean teleported;

    void markTeleported() {
        teleported = true;
    }

    void tick(AngelFakePlayer fake, long tick, TelemetryConfig config, AvatarBridgeClient client) {
        boolean forcePose = teleported || vehicle != fake.getVehicle() || dimension != fake.level().dimension();
        vehicle = fake.getVehicle();
        dimension = fake.level().dimension();
        teleported = false;
        if (forcePose || tick >= nextPose) {
            check(fake, tick, config, client, "pose", forcePose);
            nextPose = tick + 2;
        }
        check(fake, tick, config, client, "vitals", false);
        check(fake, tick, config, client, "world_env", false);

        checkEquipment(fake, tick, config, client);

        for (String kind : CUSTOM) {
            var policy = config.policy(kind);
            if (!enabled(policy) || client.hasPendingState(kind)) continue;
            var data = TelemetryCollectors.collect(fake, kind, Map.of(), false);
            String reason = custom.evaluate(fake.getPlayerId(), kind, tick, policy, config, data);
            if (reason != null) {
                if ("runtime".equals(kind)) data = TelemetryCollectors.collectRuntime(fake, true);
                client.sendStateReport(kind, reason, data);
            }
        }
    }

    // 同步槽位按原版 ItemStack 比较，原地修改数量、耐久等也能在当 tick 检出。
    private void checkEquipment(AngelFakePlayer fake, long tick, TelemetryConfig config, AvatarBridgeClient client) {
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
        checkEquipmentKind(fake, tick, config, client, "hands", hands);
        checkEquipmentKind(fake, tick, config, client, "hotbar", hotbar);
        checkEquipmentKind(fake, tick, config, client, "inventory", inventory);
    }

    private void checkEquipmentKind(AngelFakePlayer fake, long tick, TelemetryConfig config,
                                    AvatarBridgeClient client, String kind, boolean dirty) {
        var channel = channels.get(kind);
        if (dirty || channel == null || channel.needsCheck(tick, config.policy(kind))) {
            check(fake, tick, config, client, kind, false);
        }
    }

    private static final List<String> CUSTOM = List.of("runtime", "surroundings");

    private static boolean enabled(CollectorPolicy policy) {
        return policy.periodic() || policy.onChange();
    }

    private void check(AngelFakePlayer fake, long tick, TelemetryConfig config, AvatarBridgeClient client,
                       String kind, boolean force) {
        var policy = config.policy(kind);
        var channel = channels.computeIfAbsent(kind, ignored -> new Channel());
        if (!channel.ready(tick, policy, force)) return;
        var data = switch (kind) {
            case "hands" -> TelemetryCollectors.collectHands(fake, returning);
            case "hotbar" -> TelemetryCollectors.collectHotbar(fake, returning);
            default -> TelemetryCollectors.collect(fake, kind, Map.of(), false);
        };
        String reason = channel.evaluate(tick, data, force);
        if (reason != null) {
            client.sendStateReport(kind, reason, data);
        }
    }

    /** 周期校准独立计时。变化窗口从首次变脏起算，持续变化不会无限推迟刷新。 */
    static final class Channel {
        private CollectorPolicy policy;
        private Map<String, Object> previous;
        private long periodicAt;
        private long dirtySince = -1;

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

        String evaluate(long tick, Map<String, Object> data, boolean force) {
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
