package com.angelavatar.mods.capability.modules;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import net.minecraft.world.entity.projectile.Projectile;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.entity.living.LivingDamageEvent;

import com.angelavatar.mods.AngelAvatarMod;
import com.angelavatar.mods.capability.AvatarRuntimeContext;
import com.angelavatar.mods.capability.CapabilityEntry;
import com.angelavatar.mods.capability.CapabilityResult;
import com.angelavatar.mods.capability.CapabilitySet;
import com.angelavatar.mods.entity.AngelFakePlayer;

/**
 * 本地自主保命反射层（SurvivalReflex）。
 *
 * <p>在假人突发低血量受击时，不等待 LLM 响应，由本地算法直接决策并触发 {@code 0x9} 保命原语：
 * <ol>
 *   <li>若附近检测到宽度小于 3 格的通道入口 → 优先 {@code seal_entrance}（堵洞）</li>
 *   <li>若为近战威胁且头顶有空间 → 优先 {@code pillar_up}（原地垫高）</li>
 *   <li>若脚下 3 格可安全挖掘 → 兜底 {@code bury_shelter}（挖三填一）</li>
 * </ol>
 * 触发后经由 {@link CapabilitySet} 正常调度执行，结果自动进入 {@code done_task_q} 同步给 LLM。
 */
public final class SurvivalReflex {

    private static final float LOW_HEALTH_RATIO = 0.35F;
    private static final float LOW_HEALTH_ABSOLUTE = 7.0F;
    private static final long REFLEX_COOLDOWN_TICKS = 100L;

    private final Map<String, Long> lastTriggerTick = new ConcurrentHashMap<>();

    @SubscribeEvent
    public void onLivingDamage(LivingDamageEvent.Post event) {
        if (!(event.getEntity() instanceof AngelFakePlayer fake) || !fake.isAlive()) {
            return;
        }
        var cfg = com.angelavatar.mods.config.AvatarConfig.effectiveBehavior(fake.getPlayerId());
        if (!cfg.survivalReflexEnabled() || !cfg.allowWorldModify()) {
            return;
        }
        float hp = fake.getHealth();
        float maxHp = Math.max(1.0F, fake.getMaxHealth());
        if (hp > LOW_HEALTH_ABSOLUTE && (hp / maxHp) > cfg.lowHealthRatio()) {
            return;
        }

        long now = fake.level().getGameTime();
        String playerId = fake.getPlayerId();
        long cdTicks = cfg.reflexCooldownTicks();
        long prev = lastTriggerTick.getOrDefault(playerId, -cdTicks);
        if ((now - prev) < cdTicks) {
            return;
        }

        if (!SurvivalCapabilities.hasSolidBlockInInventory(fake)) {
            return;
        }

        CapabilitySet capSet = fake.getCapabilitySet();
        boolean isRanged = event.getSource().getDirectEntity() instanceof Projectile;

        String chosenAction = chooseSurvivalAction(fake, capSet, isRanged);
        if (chosenAction == null) {
            return;
        }

        lastTriggerTick.put(playerId, now);
        AvatarRuntimeContext ctx = fake.createRuntimeContext();
        capSet.runtime().stopAll(capSet, ctx);

        Map<String, Object> args = switch (chosenAction) {
            case "pillar_up" -> Map.of("height", 3);
            case "seal_entrance" -> Map.of("max_range", 4);
            default -> Map.of();
        };

        CapabilityResult res = capSet.executeByAction(chosenAction, args, ctx);
        AngelAvatarMod.LOGGER.info(
                "假人 {} 触发本地保命反射 [{}]（hp={}/{}）：{}",
                playerId, chosenAction, Math.round(hp * 10.0F) / 10.0F, Math.round(maxHp * 10.0F) / 10.0F, res.message()
        );
    }

    private static String chooseSurvivalAction(AngelFakePlayer fake, CapabilitySet capSet, boolean isRanged) {
        // 1. 窄通道入口优先堵洞
        if (isEnabled(capSet, SurvivalCapabilities.SEAL_ENTRANCE)
                && SurvivalCapabilities.findNarrowEntrance(fake, 4).isPresent()) {
            return "seal_entrance";
        }
        // 2. 近战威胁优先原地垫高
        if (!isRanged
                && isEnabled(capSet, SurvivalCapabilities.PILLAR_UP)
                && SurvivalCapabilities.canPillarHere(fake)) {
            return "pillar_up";
        }
        // 3. 远程威胁或无高空空间时，兜底挖三填一
        if (isEnabled(capSet, SurvivalCapabilities.BURY_SHELTER)
                && SurvivalCapabilities.canBuryHere(fake)) {
            return "bury_shelter";
        }
        return null;
    }

    private static boolean isEnabled(CapabilitySet capSet, int capabilityId) {
        return capSet.entry(capabilityId).map(CapabilityEntry::enabled).orElse(false);
    }

    /**
     * 苦力怕贴脸防爆盾牌反射（由 {@link AngelFakePlayer#tick()} 每 2 tick 轻量轮询）：
     * 只要身上有盾牌且苦力怕进入贴脸危险区（5.5 格内，或正在蓄爆 7.0 格内），不等待 LLM 立刻切盾面向苦力怕举盾。
     */
    public static void tickCreeperShieldReflex(AngelFakePlayer fake) {
        if (fake == null || !fake.isAlive()) {
            return;
        }
        var cfg = com.angelavatar.mods.config.AvatarConfig.effectiveBehavior(fake.getPlayerId());
        if (!cfg.survivalReflexEnabled()) {
            return;
        }
        CapabilitySet capSet = fake.getCapabilitySet();
        if (!isEnabled(capSet, SurvivalCapabilities.SHIELD_CREEPER)) {
            return;
        }
        // 已在执行 shield_creeper 则不重复触发
        for (var running : capSet.runtime().currentTasks()) {
            if (running.capabilityId() == SurvivalCapabilities.SHIELD_CREEPER) {
                return;
            }
        }
        if (!SurvivalCapabilities.hasShieldInInventory(fake)) {
            return;
        }
        var creeperOpt = SurvivalCapabilities.findNearestCreeper(fake, 7.0D);
        if (creeperOpt.isEmpty()) {
            return;
        }
        var creeper = creeperOpt.get();
        double distSq = creeper.distanceToSqr(fake);
        boolean imminent = distSq <= 5.5D * 5.5D || creeper.isIgnited() || creeper.getSwellDir() > 0;
        if (!imminent) {
            return;
        }
        AvatarRuntimeContext ctx = fake.createRuntimeContext();
        // 立刻打断当前 HAND 通道动作，切盾面向苦力怕举盾保命
        for (var running : new java.util.ArrayList<>(capSet.runtime().currentTasks())) {
            var capOpt = capSet.registry().findById(running.capabilityId());
            if (capOpt.isPresent() && capOpt.get().channel() == com.angelavatar.mods.capability.CapabilityChannel.HAND) {
                capSet.runtime().stopByCapability(running.capabilityId(), capSet, ctx);
            }
        }
        CapabilityResult res = capSet.execute(SurvivalCapabilities.SHIELD_CREEPER, Map.of(), ctx, 0L, 0L);
        if (res.isOk()) {
            AngelAvatarMod.LOGGER.info("假人 {} 触发苦力怕贴脸举盾反射（dist={}）：{}",
                    fake.getPlayerId(), Math.round(Math.sqrt(distSq) * 10.0D) / 10.0D, res.message());
        }
    }
}
