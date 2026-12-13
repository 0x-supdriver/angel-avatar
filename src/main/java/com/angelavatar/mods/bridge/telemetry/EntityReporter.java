package com.angelavatar.mods.bridge.telemetry;

import java.util.ArrayList;
import net.minecraft.world.entity.EntitySelector;
import net.minecraft.world.phys.AABB;
import com.angelavatar.mods.entity.AngelFakePlayer;
import java.util.List;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

/**
 * 实体探测与分通道配额上报算法：严格白名单 + 单次采集分类 + 两阶段配额分配。
 *
 * <p><b>输入与边界：</b>可直接遍历世界空间索引，也可输入已扫描的实体列表和探测中心 {@link Vec3}，总上限为
 * {@code maxTotalReport}。当前入口 {@link #select(List, Vec3)} 从可热更新的配置值读取上限，
 * 而非使用第三个方法参数；{@link #setMaxTotalReport(int)} 在下一次选择时生效。
 * 上限小于等于 0 时返回空列表。扫描范围由调用方决定，本类只分类和裁剪，不再次扫描世界。
 *
 * <p><b>预处理与白名单：</b>多部件实体 PartEntity 应直接跳过，或归并主体后按 UUID 去重；
 * 当前实现直接跳过部件。每个输入实体只进行一次分类，按
 * {@link EntityChannel} 的以下优先级首个命中即停止：
 * <ol>
 *   <li>FAKE_PLAYER：FakePlayer 或本模组 AngelFakePlayer，必须在 Player 之前。</li>
 *   <li>PLAYER：Player。</li>
 *   <li>ENDER_DRAGON：EnderDragon，必须在 Enemy 之前。</li>
 *   <li>ARMOR_STAND：ArmorStand。</li>
 *   <li>VEHICLE：VehicleEntity，包括船和矿车。</li>
 *   <li>GOLEM：AbstractGolem。</li>
 *   <li>PRIMED_TNT：PrimedTnt。</li>
 *   <li>AREA_EFFECT_CLOUD：AreaEffectCloud。</li>
 *   <li>ITEM：ItemEntity。</li>
 *   <li>NEUTRAL：NeutralMob，必须在 Enemy 和被动生物之前。</li>
 *   <li>HOSTILE：Enemy。</li>
 *   <li>PASSIVE：AgeableMob、WaterAnimal 或 AmbientCreature。</li>
 * </ol>
 * <p>未命中这 12 个通道的实体直接丢弃，不维护黑名单，例如 Projectile、HangingEntity、
 * Display、ExperienceOrb、FallingBlockEntity、LightningBolt、Interaction、Marker
 * 及未命中的 Mod 杂项实体。各通道独立按到探测中心的 distanceToSqr 升序排列，截断保留最近者。
 *
 * <p><b>阶段 1：固定配额。</b>初始化 {@code remainingBudget = maxTotalReport}，依次处理
 * FAKE_PLAYER(3)、ENDER_DRAGON(1)、ARMOR_STAND(1)、VEHICLE(1)、GOLEM(1)、
 * PRIMED_TNT(1)、AREA_EFFECT_CLOUD(1)。每通道取
 * {@code min(实际数量, 硬编码上限, remainingBudget)} 个最近实体并扣减余额。
 * 余额为 0 时立即返回，跳过所有后续固定通道及动态通道。
 *
 * <p><b>阶段 2：动态配额。</b>仅在余额大于 0 时执行，记余额为 B。动态通道顺序和权重为
 * PLAYER(10)、HOSTILE(8)、ITEM(5)、NEUTRAL(3)、PASSIVE(2)，权重总和为 28。
 * <ol>
 *   <li>容量只计算一次：{@code baseCap = (B * weight) / 28}，向下取整。</li>
 *   <li>{@code roundingSurplus = B - sum(baseCap)}，按上述权重顺序依次给各通道 +1，
 *       直至零头分完，得到 finalCap；不是按小数余数大小分配。</li>
 *   <li>首轮各通道取 {@code min(实际数量, finalCap)} 个最近实体。</li>
 *   <li>若仍有 {@code unusedBudget = B - sum(首轮实际提取数)}，不重新计算比例；
 *       按上述权重顺序贪心提取各通道尚未选中的最近实体，直到余额耗尽或动态通道全部取完。</li>
 * </ol>
 * <p><b>实现约束：</b>分类规则、固定上限及权重封装在 EntityChannel；距离计算一次并以
 * primitive double 保存，桶按需创建，使用整数数组维护容量及游标，避免不必要的装箱与集合复制。
 * 返回列表按实际提取顺序排列（固定阶段、动态首轮、动态补位），不保证全局距离有序，
 * 动态补位也不保证同一通道在结果中连续。
 */
public final class EntityReporter {

    /** 默认总数上限，配置键接入前使用。 */
    public static final int DEFAULT_MAX_TOTAL_REPORT = 24;

    private static volatile int maxTotalReport = DEFAULT_MAX_TOTAL_REPORT;

    private EntityReporter() {
    }

    /** 热重载入口：配置层解析后直接调用，0 表示本次不上报。 */
    public static void setMaxTotalReport(int value) {
        maxTotalReport = Math.max(0, value);
    }

    public static int maxTotalReport() {
        return maxTotalReport;
    }

    /**
     * 按通道白名单分类并做两阶段配额裁剪。
     *
     * @param scanned 采集到的原始实体列表
     * @param center  探测中心（距离只用于通道内排序与截断）
     * @return 裁剪后的实体列表，按阶段 1、阶段 2 首轮、阶段 2 补位的提取顺序排列
     */
    public static List<Entity> select(List<Entity> scanned, Vec3 center) {
        int cap = maxTotalReport;
        if (cap <= 0 || scanned == null || scanned.isEmpty() || center == null) {
            return List.of();
        }
        Scan scan = new Scan(center, cap);
        scanned.forEach(scan::accept);
        return fillPipes(scan.buckets, cap, scan.pinned);
    }

    /** 直接遍历相交区段，不构造原始实体列表。保留原查询的自身及旁观者排除规则。 */
    static List<Entity> scan(AngelFakePlayer fake, AABB box) {
        int cap = maxTotalReport;
        if (cap <= 0) return List.of();
        Scan scan = new Scan(fake.position(), cap);
        scan.target = fake.getCapabilitySet().runtime().singleTarget();
        fake.level().getEntities().get(box, entity -> {
            if (entity != fake && EntitySelector.NO_SPECTATORS.test(entity)) scan.accept(entity);
        });
        return fillPipes(scan.buckets, cap, scan.pinned);
    }

    private static final class Scan {
        private final Vec3 center;
        private java.util.UUID target;
        private Entity pinned;
        private final int cap;
        @SuppressWarnings("unchecked")
        private final List<Scored>[] buckets = (List<Scored>[]) new List<?>[EntityChannel.channelCount()];

        Scan(Vec3 center, int cap) {
            this.center = center;
            this.cap = cap;
        }

        void accept(Entity entity) {
            EntityChannel channel = EntityChannel.classify(entity);
            if (channel == null) return;
            if (target != null && target.equals(entity.getUUID())) {
                pinned = entity;
                return;
            }
            int idx = channel.ordinal();
            var bucket = buckets[idx];
            if (bucket == null) buckets[idx] = bucket = new ArrayList<>();
            // 动态通道可独占补位名额，不能按首轮权重预截断。
            int limit = channel.hardCap() < 0 ? cap : Math.min(cap, channel.hardCap());
            offer(bucket, entity, center.distanceToSqr(entity.position()), limit);
        }
    }

    /** 区段遍历不保证距离有序。只保留最近的 limit 个，等距保留较早遇到的实体。 */
    static void offer(List<Scored> bucket, Entity entity, double distance, int limit) {
        int end = bucket.size();
        if (end == limit) {
            if (distance >= bucket.get(end - 1).distSq()) return;
            bucket.remove(--end);
        }
        int start = 0;
        while (start < end) {
            int mid = (start + end) >>> 1;
            if (bucket.get(mid).distSq() <= distance) start = mid + 1;
            else end = mid;
        }
        bucket.add(start, new Scored(entity, distance));
    }

    /**
     * 两阶段配额填充（管道内部实现）。
     *
     * <p>阶段 1 按硬编码通道顺序逐个填充，余额耗尽立即终止。
     * 阶段 2 只计算一次容量（基础配额向下取整 + 零头按权重序 +1），首轮按容量提取，
     * 未满名额再按权重序贪心补足。
     */
    private static List<Entity> fillPipes(List<Scored>[] buckets, int cap, Entity pinned) {
        List<Entity> out = new ArrayList<>(cap);
        int remaining = cap;
        // 仅为扫描范围内命中白名单的唯一任务目标保留一席，计入总额和固定上限。
        EntityChannel reserved = EntityChannel.classify(pinned);
        if (pinned != null) {
            out.add(pinned);
            if (--remaining == 0) return out;
        }

        // 阶段 1：硬编码通道按固定顺序分配
        for (EntityChannel channel : EntityChannel.phase1()) {
            List<Scored> bucket = buckets[channel.ordinal()];
            if (bucket == null) {
                continue;
            }
            int take = Math.min(Math.min(bucket.size(), channel.hardCap() - (channel == reserved ? 1 : 0)), remaining);
            for (int i = 0; i < take; i++) {
                out.add(bucket.get(i).entity());
            }
            remaining -= take;
            if (remaining == 0) {
                return out;
            }
        }

        // 阶段 2：动态权重通道分配余量
        if (remaining <= 0) {
            return out;
        }
        int budget = remaining;
        EntityChannel[] dynamic = EntityChannel.phase2();
        int[] finalCap = new int[dynamic.length];
        int sum = 0;
        for (int i = 0; i < dynamic.length; i++) {
            finalCap[i] = budget * dynamic[i].weight() / EntityChannel.WEIGHT_SUM;
            sum += finalCap[i];
        }
        int surplus = budget - sum;
        for (int i = 0; i < dynamic.length && surplus > 0; i++) {
            finalCap[i]++;
            surplus--;
        }

        // 首轮：按容量提取
        int[] cursor = new int[dynamic.length];
        int taken = 0;
        for (int i = 0; i < dynamic.length; i++) {
            List<Scored> bucket = buckets[dynamic[i].ordinal()];
            int size = bucket == null ? 0 : bucket.size();
            int take = Math.min(size, finalCap[i]);
            for (int k = 0; k < take; k++) {
                out.add(bucket.get(k).entity());
            }
            cursor[i] = take;
            taken += take;
        }

        // 二次填充：不再按比例，直接按权重序贪心补足未满名额
        int unused = budget - taken;
        for (int i = 0; i < dynamic.length && unused > 0; i++) {
            List<Scored> bucket = buckets[dynamic[i].ordinal()];
            if (bucket == null) {
                continue;
            }
            while (unused > 0 && cursor[i] < bucket.size()) {
                out.add(bucket.get(cursor[i]++).entity());
                unused--;
            }
        }
        return out;
    }

    record Scored(Entity entity, double distSq) {
    }
}
