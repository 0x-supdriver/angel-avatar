package com.angelavatar.mods.capability.modules;

import java.util.Comparator;
import java.util.List;
import java.util.Map;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

import com.angelavatar.mods.capability.AvatarRuntimeContext;
import com.angelavatar.mods.capability.Capability;
import com.angelavatar.mods.capability.CapabilityChannel;
import com.angelavatar.mods.capability.CapabilityHandler;
import com.angelavatar.mods.capability.CapabilityId;
import com.angelavatar.mods.capability.CapabilityRegistry;
import com.angelavatar.mods.capability.CapabilityResult;
import com.angelavatar.mods.capability.ParamSchema;
import com.angelavatar.mods.capability.Task;
import com.angelavatar.mods.entity.AngelFakePlayer;

/**
 * 0x3 交互与战斗能力子模块：interact_block / attack / use_item。
 */
public final class InteractionCapabilities {

    public static final int ID_INTERACT_BLOCK = CapabilityId.encode(CapabilityId.MODULE_INTERACTION, 0x00);
    public static final int ID_INTERACT_ENTITY = CapabilityId.encode(CapabilityId.MODULE_INTERACTION, 0x01);
    public static final int ID_USE_ITEM = CapabilityId.encode(CapabilityId.MODULE_INTERACTION, 0x02);
    public static final int ID_ATTACK = CapabilityId.encode(CapabilityId.MODULE_INTERACTION, 0x03);
    public static final int ID_KITE = CapabilityId.encode(CapabilityId.MODULE_INTERACTION, 0x04);
    public static final int ID_FRENZY_ATTACK = CapabilityId.encode(CapabilityId.MODULE_INTERACTION, 0x05);
    public static final int ID_KILL_AURA = CapabilityId.encode(CapabilityId.MODULE_INTERACTION, 0x06);

    private InteractionCapabilities() {
    }

    public static void registerAll(CapabilityRegistry registry) {
        registry.register(new Capability(
                ID_INTERACT_BLOCK,
                "interact_block",
                "平滑转头瞄准并右键点击指定坐标的方块（如门、按钮、拉杆、床等）",
                CapabilityChannel.HAND,
                true,
                true,
                10,
                List.of(
                        ParamSchema.required("x", ParamSchema.ParamType.INT, "-30000000..30000000"),
                        ParamSchema.required("y", ParamSchema.ParamType.INT, "-64..320"),
                        ParamSchema.required("z", ParamSchema.ParamType.INT, "-30000000..30000000")
                ),
                new InteractBlockHandler()
        ));

        registry.register(new Capability(
                ID_INTERACT_ENTITY,
                "interact_entity",
                "右键交互指定名称或 3.0 格内最近的实体（如村民、动物、船只等）",
                CapabilityChannel.HAND,
                true,
                true,
                10,
                List.of(
                        ParamSchema.optional("target", ParamSchema.ParamType.STRING, "", "len:0..64")
                ),
                InteractionCapabilities::handleInteractEntity
        ));

        registry.register(new Capability(
                ID_ATTACK,
                "attack",
                "近战攻击目标（3.0 格内直接出刀；3~16 格内自动 3D A* 绕障追近；支持 until_dead=true 持续追杀直到目标死亡或超出 16 格范围；超过 16 格请先 move 走近）",
                CapabilityChannel.HAND,
                true,
                true,
                10,
                List.of(
                        ParamSchema.optional("target", ParamSchema.ParamType.STRING, "", "len:0..64"),
                        ParamSchema.optional("jump_crit", ParamSchema.ParamType.BOOL, false, "true|false"),
                        ParamSchema.optional("until_dead", ParamSchema.ParamType.BOOL, false, "true|false")
                ),
                new AttackHandler()
        ));

        registry.register(new Capability(
                ID_USE_ITEM,
                "use_item",
                "右键使用主手或副手物品（支持 slot 切槽、target=目标名 自动绕障找视野并按投掷物/弓弩精确抛物线瞄准、或传 x/y/z 坐标精确抛物线投掷末影珍珠/鸡蛋/雪球/药水、shots=1..16 连续发射；弩自动完成「装填+发射」全流程）",
                CapabilityChannel.HAND,
                true,
                true,
                10,
                List.of(
                        ParamSchema.optional("hand", ParamSchema.ParamType.ENUM, "main", "main|off"),
                        ParamSchema.optional("hold_ticks", ParamSchema.ParamType.INT, 0, "0..200"),
                        ParamSchema.optional("slot", ParamSchema.ParamType.INT, -1, "-1..35"),
                        ParamSchema.optional("target", ParamSchema.ParamType.STRING, "", "len:0..64"),
                        ParamSchema.optional("x", ParamSchema.ParamType.FLOAT, null, "可选抛物线瞄准目标 X 坐标"),
                        ParamSchema.optional("y", ParamSchema.ParamType.FLOAT, null, "可选抛物线瞄准目标 Y 坐标"),
                        ParamSchema.optional("z", ParamSchema.ParamType.FLOAT, null, "可选抛物线瞄准目标 Z 坐标"),
                        ParamSchema.optional("shots", ParamSchema.ParamType.INT, 1, "1..16")
                ),
                new UseItemHandler()
        ));

        registry.register(new Capability(
                ID_KITE,
                "kite",
                "自动放风筝战斗（16 格内自动 3D A* 绕障追击、拉扯距离并蓄力攻击；支持 until_dead=true 持续追杀直到目标死亡或超出 16 格范围）",
                CapabilityChannel.LOCOMOTION,
                true,
                true,
                20,
                List.of(
                        ParamSchema.optional("target", ParamSchema.ParamType.STRING, "", "len:0..64"),
                        ParamSchema.optional("duration_ticks", ParamSchema.ParamType.INT, 100, "20..1200"),
                        ParamSchema.optional("jump_crit", ParamSchema.ParamType.BOOL, false, "true|false"),
                        ParamSchema.optional("until_dead", ParamSchema.ParamType.BOOL, false, "true|false")
                ),
                new KiteHandler()
        ));

        registry.register(new Capability(
                ID_FRENZY_ATTACK,
                "frenzy_attack",
                "【疯狗攻击】近战无差别连斩（使出时会在公屏大喊技能名！自动锁定范围内最近的可攻击生物，3D A* 绕障追击砍死后无缝切换下一个最近目标，直到清空范围或超时；target 留空则无差别攻击所有非玩家生物，默认不打玩家除非开启 enable_pvp）",
                CapabilityChannel.HAND,
                true,
                true,
                20,
                List.of(
                        ParamSchema.optional("target", ParamSchema.ParamType.STRING, "", "len:0..64"),
                        ParamSchema.optional("radius", ParamSchema.ParamType.FLOAT, 16.0, "3..24"),
                        ParamSchema.optional("duration_ticks", ParamSchema.ParamType.INT, 600, "40..2400"),
                        ParamSchema.optional("jump_crit", ParamSchema.ParamType.BOOL, false, "true|false")
                ),
                new FrenzyAttackHandler()
        ));

        registry.register(new Capability(
                ID_KILL_AURA,
                "kill_aura",
                "【杀戮光环】发动前会在公屏自动大喊“rua～杀～戮～光～环～”，随后高速旋转（视觉悬浮 0.2 格）并模拟鼠标连点左键；16 格内存在可攻击目标时会自动追击贴近并保持旋转攻击，无目标时原地转圈（灵感来自B站UP主月影Yancie；严格遵循高版本武器攻击冷却CD结算伤害，连点过快时CD转不出来因此伤害很低——不强，但很好玩；默认不误伤队友假人且遵循 enable_pvp）",
                CapabilityChannel.HAND,
                true,
                true,
                20,
                List.of(
                        ParamSchema.optional("duration_ticks", ParamSchema.ParamType.INT, 100, "20..600"),
                        ParamSchema.optional("spin_speed", ParamSchema.ParamType.FLOAT, null, "15..165"),
                        ParamSchema.optional("click_interval_ticks", ParamSchema.ParamType.INT, null, "1..10"),
                        ParamSchema.optional("damage_scale", ParamSchema.ParamType.FLOAT, null, "0.1..1.0")
                ),
                new KillAuraHandler()
        ));
    }

    /** 拟真交互方块处理器：先平滑转头对准目标方块中心，再挥手调用原版 useItemOn。 */
    private static final class InteractBlockHandler implements CapabilityHandler.ControlsLook {
        private static final String KEY_POS = "ib_pos";
        private static final String KEY_START = "ib_start";

        @Override
        public CapabilityResult start(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
            AngelFakePlayer player = ctx.fakePlayer();
            if (player == null) {
                return CapabilityResult.failed("假人未上线。");
            }
            int x = ((Number) args.get("x")).intValue();
            int y = ((Number) args.get("y")).intValue();
            int z = ((Number) args.get("z")).intValue();
            BlockPos pos = new BlockPos(x, y, z);
            if (!GameInteractionHelper.isWithinBlockReach(player, pos)) {
                return CapabilityResult.failed("目标方块超出原版触及距离（4.5 格），请先用 move 走近。");
            }
            task.putState(KEY_POS, pos);
            task.putState(KEY_START, ctx.gameTime());
            return CapabilityResult.accepted(task.uuid(), "正在转头并交互方块 (" + x + ", " + y + ", " + z + ")...");
        }

        @Override
        public boolean tick(AvatarRuntimeContext ctx, Task task) {
            AngelFakePlayer player = ctx.fakePlayer();
            BlockPos pos = task.getState(KEY_POS, BlockPos.class);
            if (player == null || !player.isAlive() || pos == null) {
                return true;
            }
            if (!GameInteractionHelper.isWithinBlockReach(player, pos)) {
                return true;
            }
            Vec3 center = Vec3.atCenterOf(pos);
            float[] angles = GameInteractionHelper.computeLookAngles(player.getEyePosition(), center);
            boolean aimed = GameInteractionHelper.smoothLookTowards(player, angles[0], angles[1], 42.0F, 34.0F);
            Long startTick = task.getState(KEY_START, Long.class);
            long elapsed = startTick != null ? (ctx.gameTime() - startTick) : 10L;
            if (!aimed && elapsed < 10L) {
                return false;
            }
            Integer holdTicks = task.getState("ib_aim_hold", Integer.class);
            int nextHold = (holdTicks == null ? 0 : holdTicks) + 1;
            if (nextHold < 6) {
                task.putState("ib_aim_hold", nextHold);
                return false;
            }
            Level level = player.level();
            BlockHitResult hit = new BlockHitResult(center, Direction.UP, pos, false);
            player.swing(InteractionHand.MAIN_HAND, true);
            var useResult = player.gameMode.useItemOn(player, level, player.getMainHandItem(),
                    InteractionHand.MAIN_HAND, hit);
            if (!useResult.consumesAction()) {
                // P14：方块交互没有生效（无权限/被其他机制拦截/手上物品不能用在该方块上）不能记成 completed
                task.markFailed("interact_failed: 交互未生效（目标被保护、无权限或该物品不可用于此方块）");
            }
            return true;
        }
    }

    private static CapabilityResult handleInteractEntity(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
        AngelFakePlayer player = ctx.fakePlayer();
        if (player == null) {
            return CapabilityResult.failed("假人未上线。");
        }
        String targetName = args.get("target") != null ? String.valueOf(args.get("target")).trim() : "";
        double reach = player.entityInteractionRange();
        Vec3 eye = player.getEyePosition();
        var chosen = player.level().getEntities(player, new AABB(eye, eye).inflate(reach + 1.5D),
                        e -> e.isAlive() && eyeDistanceToBox(eye, e.getBoundingBox()) <= reach)
                .stream()
                .filter(e -> matchesEntityTarget(e, targetName))
                .min(Comparator.comparingDouble(e -> eyeDistanceToBox(eye, e.getBoundingBox())))
                .orElse(null);
        if (chosen == null) {
            return CapabilityResult.failed(String.format("%.1f 格内未找到可交互的实体，请先用 move 走近。", reach));
        }
        player.swing(InteractionHand.MAIN_HAND, true);
        var interactResult = player.interactOn(chosen, InteractionHand.MAIN_HAND, Vec3.ZERO);
        // 载具类交互状态兜底：船/矿车等交互后校验 isPassenger，未坐上时尝试 startRiding 兜底并如实反馈
        boolean isVehicleTarget = chosen instanceof net.minecraft.world.entity.vehicle.boat.AbstractBoat
                || chosen instanceof net.minecraft.world.entity.vehicle.minecart.AbstractMinecart;
        if (isVehicleTarget) {
            if (!player.isPassenger()) {
                player.startRiding(chosen);
            }
            if (!player.isPassenger() || player.getVehicle() != chosen) {
                return CapabilityResult.failed("已交互载具 " + chosen.getName().getString() + "，但未能成功乘坐。");
            }
            return CapabilityResult.success("已坐上载具 " + chosen.getName().getString() + "。");
        }
        if (!interactResult.consumesAction()) {
            return CapabilityResult.failed("interact_failed: 实体 " + chosen.getName().getString()
                    + " 对该交互无响应（可能已死亡、被驯服或手上物品不可用）。");
        }
        return CapabilityResult.success("已交互实体 " + chosen.getName().getString() + "。");
    }

    private static final class AttackHandler implements CapabilityHandler.ControlsLook {
        private static final String KEY_TARGET_NAME = "atk_target_name";
        private static final String KEY_START_TICK = "atk_start_tick";
        private static final String KEY_JUMP_CRIT = "atk_jump_crit";
        private static final String KEY_JUMPED = "atk_jumped";
        private static final String KEY_UNTIL_DEAD = "atk_until_dead";
        private static final String KEY_PATH_FOLLOWER = "atk_path_follower";

        private static final double AUTO_CHASE_RANGE = 16.0D;

        @Override
        public CapabilityResult start(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
            AngelFakePlayer player = ctx.fakePlayer();
            if (player == null) {
                return CapabilityResult.failed("假人未上线。");
            }
            String targetName = args.get("target") != null ? String.valueOf(args.get("target")).trim() : "";
            boolean jumpCrit = Boolean.TRUE.equals(args.get("jump_crit"));
            boolean untilDead = Boolean.TRUE.equals(args.get("until_dead"));

            double reach = player.entityInteractionRange();
            LivingEntity chosen = findTarget(player, reach, targetName);
            boolean needChase = false;
            if (chosen == null) {
                chosen = findTarget(player, AUTO_CHASE_RANGE, targetName);
                needChase = (chosen != null);
            }
            if (chosen == null) {
                return CapabilityResult.failed(String.format("%.0f 格内未找到可攻击的目标%s（若目标过远，请先用 move 走近些，或使用 kite 持续追战）。",
                        AUTO_CHASE_RANGE, targetName.isEmpty() ? "" : "：" + targetName));
            }
            if (!com.angelavatar.mods.config.AvatarConfig.effectiveEnablePvp(player.getPlayerId())
                    && chosen instanceof net.minecraft.world.entity.player.Player
                    && !(chosen instanceof AngelFakePlayer)) {
                return CapabilityResult.failed("服务端已关闭假人 PVP（enable_pvp=false），拒绝攻击玩家。");
            }

            task.bindTarget(chosen.getUUID(), ctx.capabilitySet().runtime());
            LocomotionCapabilities.pauseFollowForAttack(ctx);
            if (!needChase && !untilDead) {
                float[] angles = GameInteractionHelper.computeLookAngles(player.getEyePosition(), chosen.getEyePosition());
                boolean aimed = GameInteractionHelper.smoothLookTowards(player, angles[0], angles[1], 35.0F, 25.0F);
                if (!jumpCrit && aimed) {
                    player.swing(InteractionHand.MAIN_HAND, true);
                    player.attack(chosen);
                    return CapabilityResult.success("已攻击 " + chosen.getName().getString() + "。");
                }
            }

            task.putState(KEY_TARGET_NAME, targetName);
            task.putState(KEY_START_TICK, ctx.gameTime());
            task.putState(KEY_JUMP_CRIT, jumpCrit);
            task.putState(KEY_UNTIL_DEAD, untilDead);
            task.putState(KEY_PATH_FOLLOWER, new LocalAStarPathfinder.PathFollower());
            boolean jumped = false;
            if (!needChase && jumpCrit && player.onGround()) {
                player.jumpFromGround();
                jumped = true;
            }
            task.putState(KEY_JUMPED, jumped);
            return CapabilityResult.accepted(task.uuid(),
                    untilDead
                            ? ("开始追杀 " + chosen.getName().getString() + "（直至击杀或目标脱离 16 格范围）...")
                            : (needChase
                                    ? ("正在 3D A* 绕障追近并攻击 " + chosen.getName().getString() + "...")
                                    : ((jumpCrit ? "瞄准并准备跳劈 " : "正在转向攻击 ") + chosen.getName().getString() + "。")));
        }

        @Override
        public boolean tick(AvatarRuntimeContext ctx, Task task) {
            LocomotionCapabilities.pauseFollowForAttack(ctx);
            boolean done = advance(ctx, task);
            if (done) cancelPath(task);
            return done;
        }

        private static void cancelPath(Task task) {
            var follower = task.getState(KEY_PATH_FOLLOWER, LocalAStarPathfinder.PathFollower.class);
            if (follower != null) follower.cancel();
        }

        private boolean advance(AvatarRuntimeContext ctx, Task task) {
            AngelFakePlayer player = ctx.fakePlayer();
            if (player == null || !player.isAlive()) {
                return true;
            }
            boolean untilDead = Boolean.TRUE.equals(task.getState(KEY_UNTIL_DEAD, Boolean.class));
            Long startTick = task.getState(KEY_START_TICK, Long.class);
            long elapsed = startTick != null ? (ctx.gameTime() - startTick) : 0L;
            if (elapsed > (untilDead ? 1200L : 100L)) {
                player.setSprinting(false);
                player.setShiftKeyDown(false);
                return true;
            }
            String targetName = task.getState(KEY_TARGET_NAME, String.class);
            double reach = player.entityInteractionRange();
            LivingEntity chosen = findTarget(player, reach, targetName);
            if (chosen != null) task.bindTarget(chosen.getUUID(), ctx.capabilitySet().runtime());
            if (chosen == null) {
                LivingEntity farTarget = findTarget(player, AUTO_CHASE_RANGE, targetName);
                if (farTarget == null) {
                    player.setSprinting(false);
                    player.setShiftKeyDown(false);
                    // P14：目标消失/走远必须报 failed，否则 AI 会把"没打到"当成打完了
                    task.markFailed("target_lost: 目标已死亡、消失或超出 " + (int) AUTO_CHASE_RANGE + " 格");
                    return true;
                }
                task.bindTarget(farTarget.getUUID(), ctx.capabilitySet().runtime());
                double dist = player.position().distanceTo(farTarget.position());
                var follower = task.getState(KEY_PATH_FOLLOWER, LocalAStarPathfinder.PathFollower.class);
                if (follower == null) {
                    follower = new LocalAStarPathfinder.PathFollower();
                    task.putState(KEY_PATH_FOLLOWER, follower);
                }
                follower.stepTowards(player, farTarget.position(), !player.hasLineOfSight(farTarget), dist > 5.0D, ctx.gameTime());
                return false;
            }
            player.setSprinting(false);
            player.setShiftKeyDown(false);
            float[] angles = GameInteractionHelper.computeLookAngles(player.getEyePosition(), chosen.getEyePosition());
            boolean aimed = GameInteractionHelper.smoothLookTowards(player, angles[0], angles[1], 35.0F, 25.0F);

            boolean jumpCrit = Boolean.TRUE.equals(task.getState(KEY_JUMP_CRIT, Boolean.class));
            boolean jumped = Boolean.TRUE.equals(task.getState(KEY_JUMPED, Boolean.class));
            if (untilDead) {
                float charge = player.getAttackStrengthScale(0.5F);
                // 严格按原版下落暴击条件：必须已进入真实下落段（!onGround && fallDistance > 0），不人为篡改 fallDistance
                boolean falling = !player.onGround() && player.fallDistance > 0.0F;
                if (charge >= 0.9F && aimed) {
                    if (jumpCrit && player.onGround()) {
                        player.jumpFromGround();
                    } else if (!jumpCrit || falling) {
                        player.swing(InteractionHand.MAIN_HAND, true);
                        player.attack(chosen);
                        if (!chosen.isAlive()) {
                            return true;
                        }
                    }
                }
                return false;
            }
            if (!jumpCrit) {
                if (aimed || elapsed >= 6L) {
                    player.swing(InteractionHand.MAIN_HAND, true);
                    player.attack(chosen);
                    return true;
                }
                return false;
            }

            if (!jumped) {
                if (aimed || elapsed >= 6L) {
                    if (player.onGround()) {
                        player.jumpFromGround();
                    }
                    task.putState(KEY_JUMPED, true);
                }
                return false;
            }

            if ((!player.onGround() && player.fallDistance > 0.0F)
                    || (elapsed > 14L && player.onGround())) {
                player.swing(InteractionHand.MAIN_HAND, true);
                player.attack(chosen);
                return true;
            }
            return false;
        }

        @Override
        public void onCancel(AvatarRuntimeContext ctx, Task task) {
            cancelPath(task);
            AngelFakePlayer player = ctx.fakePlayer();
            if (player != null) {
                player.setSprinting(false);
                player.setShiftKeyDown(false);
            }
        }
    }

    private static boolean matchesEntityTarget(net.minecraft.world.entity.Entity e, String targetName) {
        if (targetName == null || targetName.isEmpty()) {
            return true;
        }
        String q = targetName.trim().toLowerCase(java.util.Locale.ROOT);
        String name = e.getName().getString().toLowerCase(java.util.Locale.ROOT);
        if (name.equals(q) || name.contains(q)) {
            return true;
        }
        String typeId = net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getKey(e.getType())
                .toString().toLowerCase(java.util.Locale.ROOT);
        return typeId.equals(q) || typeId.endsWith(":" + q) || typeId.contains(q);
    }

    /** 计算眼睛位置到目标碰撞箱 AABB 最近点的欧氏距离（与原版玩家触及判定一致，避免垂直攻击距离超标）。 */
    private static double eyeDistanceToBox(Vec3 eye, AABB box) {
        double cx = Math.max(box.minX, Math.min(eye.x, box.maxX));
        double cy = Math.max(box.minY, Math.min(eye.y, box.maxY));
        double cz = Math.max(box.minZ, Math.min(eye.z, box.maxZ));
        return eye.distanceTo(new Vec3(cx, cy, cz));
    }

    private static LivingEntity findTarget(AngelFakePlayer player, double reach, String targetName) {
        Vec3 eye = player.getEyePosition();
        AABB searchBox = new AABB(eye, eye).inflate(reach + 1.5D);
        boolean allowPvp = com.angelavatar.mods.config.AvatarConfig.effectiveEnablePvp(player.getPlayerId());
        return player.level().getEntitiesOfClass(
                        LivingEntity.class,
                        searchBox,
                        e -> e != player && e.isAlive()
                                && eyeDistanceToBox(eye, e.getBoundingBox()) <= reach
                                && (allowPvp || !(e instanceof net.minecraft.world.entity.player.Player) || (e instanceof AngelFakePlayer))
                ).stream()
                .filter(e -> matchesEntityTarget(e, targetName))
                .min(Comparator.comparingDouble(e -> eyeDistanceToBox(eye, e.getBoundingBox())))
                .orElse(null);
    }

    /**
     * 拟真使用物品处理器：
     * - {@code hold_ticks == 0}：即时点击使用（雪球/末影珍珠/桶/打火石等）；
     * - {@code hold_ticks > 0}：持续按住右键蓄力指定 tick（拉弓/蓄弩/举盾/喝药水/三叉戟），
     *   若物品自动完成（如药水喝完）则提前结束，否则到期调用 {@code player.releaseUsingItem()} 释放。
     */
    private static final class UseItemHandler implements CapabilityHandler.ControlsLook {
        private static final String KEY_RELEASE_TICK = "use_release_tick";
        private static final String KEY_HAND = "use_hand";
        private static final String KEY_RETRY_HOLD = "use_retry_hold";
        private static final String KEY_SWITCH = "use_switch";
        private static final String KEY_REQ_HOLD = "use_req_hold";
        private static final String KEY_STARTED = "use_started";
        private static final String KEY_TARGET_NAME = "use_target_name";
        private static final String KEY_TARGET_POS = "use_target_pos";
        private static final String KEY_LOS_DEADLINE = "use_los_deadline";
        private static final String KEY_PATH_FOLLOWER = "use_path_follower";
        private static final String KEY_CROSSBOW_FIRE_NEXT = "use_crossbow_fire_next";
        private static final String KEY_SHOTS_LEFT = "use_shots_left";
        private static final String KEY_NEXT_SHOT_TICK = "use_next_shot_tick";
        private static final String KEY_WAS_TRIDENT = "use_was_trident";
        private static final String KEY_WAIT_TRIDENT_UNTIL = "use_wait_trident_until";
        private static final String KEY_USED_ITEM = "use_used_item";
        private static final String KEY_USED_ITEM_NAME = "use_used_item_name";
        private static final String KEY_USE_DURATION = "use_duration";
        private static final String KEY_LAST_REMAINING = "use_last_remaining";

        private static final double RANGED_SEARCH_RANGE = 24.0D;

        @Override
        public CapabilityResult start(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
            AngelFakePlayer player = ctx.fakePlayer();
            if (player == null) {
                return CapabilityResult.failed("假人未上线。");
            }
            String handStr = String.valueOf(args.getOrDefault("hand", "main"));
            InteractionHand hand = "off".equalsIgnoreCase(handStr) ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND;
            int reqHoldTicks = args.get("hold_ticks") instanceof Number n ? Math.max(0, n.intValue()) : 0;
            int reqSlot = args.get("slot") instanceof Number n ? n.intValue() : -1;
            String targetName = args.get("target") != null ? String.valueOf(args.get("target")).trim() : "";
            Vec3 targetPos = (args.get("x") instanceof Number nx && args.get("y") instanceof Number ny && args.get("z") instanceof Number nz)
                    ? new Vec3(nx.doubleValue(), ny.doubleValue(), nz.doubleValue())
                    : null;
            int shots = args.get("shots") instanceof Number n ? Math.max(1, Math.min(16, n.intValue())) : 1;

            task.putState(KEY_HAND, hand);
            task.putState(KEY_REQ_HOLD, reqHoldTicks);
            task.putState(KEY_TARGET_NAME, targetName);
            task.putState(KEY_TARGET_POS, targetPos);
            task.putState(KEY_SHOTS_LEFT, shots);
            task.putState(KEY_CROSSBOW_FIRE_NEXT, Boolean.FALSE);

            // 若指定了远程目标，先校验目标是否存在于 24 格内
            LivingEntity rangedTarget = null;
            if (!targetName.isEmpty()) {
                rangedTarget = findTarget(player, RANGED_SEARCH_RANGE, targetName);
                if (rangedTarget != null) task.bindTarget(rangedTarget.getUUID(), ctx.capabilitySet().runtime());
                if (rangedTarget == null) {
                    return CapabilityResult.failed("24 格内未找到远程目标：" + targetName + "，请先用 move 走近。");
                }
            }

            // 若指定了主手目标槽位（0-35），先通过 HandItemSwitcher 切到主手第 0 格再蓄力/使用
            if (hand == InteractionHand.MAIN_HAND && reqSlot >= 0) {
                if (player.getInventory().getItem(reqSlot).isEmpty()) {
                    return CapabilityResult.failed("指定槽位 " + reqSlot + " 为空，无法使用。");
                }
                HandItemSwitcher.Session switcher = HandItemSwitcher.beginBySlot(player, reqSlot);
                if (switcher.isNotFound()) {
                    return CapabilityResult.failed("无效的格子序号：" + reqSlot + "。");
                }
                if (switcher.step(player, ctx.gameTime()) == HandItemSwitcher.Status.ROLLING) {
                    task.putState(KEY_SWITCH, switcher);
                    task.putState(KEY_STARTED, Boolean.FALSE);
                    task.putState(KEY_LOS_DEADLINE, ctx.gameTime() + 100L);
                    return CapabilityResult.accepted(task.uuid(),
                            "正在切出槽位 " + reqSlot + " 物品并准备使用...");
                }
            }

            // 若指定了远程目标但当前视线被遮挡，先自动 3D A* 绕障走到清晰视野位置再瞄准发射
            if (rangedTarget != null) {
                if (!player.hasLineOfSight(rangedTarget)) {
                    task.putState(KEY_STARTED, Boolean.FALSE);
                    task.putState(KEY_LOS_DEADLINE, ctx.gameTime() + 80L);
                    task.putState(KEY_PATH_FOLLOWER, new LocalAStarPathfinder.PathFollower());
                    return CapabilityResult.accepted(task.uuid(),
                            "目标 " + rangedTarget.getName().getString() + " 被障碍遮挡，正在绕障寻找清晰射击视野...");
                }
                aimAtRangedTarget(player, rangedTarget, hand, reqHoldTicks);
            } else if (targetPos != null) {
                aimAtRangedPos(player, targetPos, hand, reqHoldTicks);
            }

            return beginUseNow(ctx, task, player, hand, reqHoldTicks);
        }

        private static void aimAtRangedTarget(AngelFakePlayer player, LivingEntity target, InteractionHand hand, int reqHoldTicks) {
            Vec3 aimTarget = new Vec3(target.getX(), target.getY() + target.getBbHeight() * 0.55D, target.getZ());
            aimAtRangedPos(player, aimTarget, hand, reqHoldTicks);
        }

        private static void aimAtRangedPos(AngelFakePlayer player, Vec3 targetPos, InteractionHand hand, int reqHoldTicks) {
            var stack = player.getItemInHand(hand != null ? hand : InteractionHand.MAIN_HAND);
            var profile = ProjectileBallistics.profileForItem(stack, reqHoldTicks);
            float[] angles = ProjectileBallistics.computeAimAngles(player.getEyePosition(), targetPos, profile);
            GameInteractionHelper.applyLook(player, angles[0], angles[1]);
        }

        private static CapabilityResult beginUseNow(AvatarRuntimeContext ctx, Task task,
                                                    AngelFakePlayer player, InteractionHand hand, int reqHoldTicks) {
            var stack = player.getItemInHand(hand);
            if (stack.isEmpty()) {
                return CapabilityResult.failed((hand == InteractionHand.OFF_HAND ? "副手" : "主手") + "为空，无法使用物品。");
            }
            int holdTicks = reqHoldTicks;
            boolean isUnchargedCrossbow = stack.is(net.minecraft.world.item.Items.CROSSBOW)
                    && !net.minecraft.world.item.CrossbowItem.isCharged(stack);
            boolean isChargeableWeapon = stack.is(net.minecraft.world.item.Items.BOW)
                    || stack.is(net.minecraft.world.item.Items.TRIDENT)
                    || isUnchargedCrossbow;
            // 弓/三叉戟/弩在未显式传 hold_ticks 时自动赋予合理默认蓄力时长（弩自动适配快速装填附魔）
            if (isUnchargedCrossbow) {
                int minCharge = net.minecraft.world.item.CrossbowItem.getChargeDuration(stack, player) + 2;
                holdTicks = Math.max(holdTicks, minCharge);
            } else if (holdTicks <= 0) {
                if (stack.is(net.minecraft.world.item.Items.BOW)) {
                    holdTicks = 20;
                } else if (stack.is(net.minecraft.world.item.Items.TRIDENT)) {
                    holdTicks = 12;
                }
            }
            boolean retryOnInterrupt = stack.is(net.minecraft.world.item.Items.SHIELD);

            player.swing(hand, true);
            var useRes = player.gameMode.useItem(player, player.level(), stack, hand);
            if (useRes == net.minecraft.world.InteractionResult.PASS && !player.isUsingItem()) {
                return CapabilityResult.failed((hand == InteractionHand.OFF_HAND ? "副手" : "主手")
                        + "当前拿的是 " + stack.getHoverName().getString()
                        + "，无法右键使用（如需使用三叉戟/弓/弩请先传 slot 参数切槽或用 select_slot）。");
            }
            if (useRes == net.minecraft.world.InteractionResult.FAIL
                    || (isChargeableWeapon && !player.isUsingItem())) {
                return CapabilityResult.failed("使用 " + stack.getHoverName().getString()
                        + " 失败（如激流三叉戟需在水中/雨中，弓/弩需箭矢或副手烟花火箭，或当前条件不满足）。");
            }
            int useDuration = stack.getUseDuration(player);
            if (holdTicks <= 0 && player.isUsingItem() && useDuration > 0 && useDuration < 72000) {
                holdTicks = useDuration + 2;
            }
            if (holdTicks <= 0 || (!player.isUsingItem() && !retryOnInterrupt)) {
                int shotsLeft = task.getState(KEY_SHOTS_LEFT, Integer.class) != null
                        ? task.getState(KEY_SHOTS_LEFT, Integer.class) - 1 : 0;
                task.putState(KEY_SHOTS_LEFT, shotsLeft);
                if (shotsLeft > 0) {
                    task.putState(KEY_STARTED, Boolean.FALSE);
                    task.putState(KEY_NEXT_SHOT_TICK, ctx.gameTime() + 4L);
                    return CapabilityResult.accepted(task.uuid(), "已发射 1 发，准备继续连射...");
                }
                return CapabilityResult.success("已使用 " + (hand == InteractionHand.OFF_HAND ? "副手" : "主手") + " 物品。");
            }
            task.putState(KEY_STARTED, Boolean.TRUE);
            task.putState(KEY_RELEASE_TICK, ctx.gameTime() + holdTicks);
            task.putState(KEY_HAND, hand);
            task.putState(KEY_RETRY_HOLD, retryOnInterrupt);
            task.putState(KEY_CROSSBOW_FIRE_NEXT, isUnchargedCrossbow);
            task.putState(KEY_WAS_TRIDENT, stack.is(net.minecraft.world.item.Items.TRIDENT));
            task.putState(KEY_USED_ITEM, stack.getItem());
            task.putState(KEY_USED_ITEM_NAME, stack.getHoverName().getString());
            task.putState(KEY_USE_DURATION, useDuration);
            task.putState(KEY_LAST_REMAINING, player.getUseItemRemainingTicks());
            return CapabilityResult.accepted(task.uuid(),
                    isUnchargedCrossbow
                            ? ("正在装填弩并准备自动发射（" + holdTicks + " tick）...")
                            : ("正在持续使用 " + (hand == InteractionHand.OFF_HAND ? "副手" : "主手") + " 物品（" + holdTicks + " tick）..."));
        }

        @Override
        public boolean tick(AvatarRuntimeContext ctx, Task task) {
            AngelFakePlayer player = ctx.fakePlayer();
            if (player == null || !player.isAlive()) {
                task.markFailed("avatar_unavailable: 假人已离线或死亡");
                return true;
            }
            String targetName = task.getState(KEY_TARGET_NAME, String.class);
            Vec3 targetPos = task.getState(KEY_TARGET_POS, Vec3.class);
            InteractionHand curHand = task.getState(KEY_HAND, InteractionHand.class);
            if (curHand == null) {
                curHand = InteractionHand.MAIN_HAND;
            }
            Integer curReqHoldObj = task.getState(KEY_REQ_HOLD, Integer.class);
            int curReqHold = curReqHoldObj != null ? curReqHoldObj : 0;
            LivingEntity rangedTarget = (targetName != null && !targetName.isEmpty())
                    ? findTarget(player, RANGED_SEARCH_RANGE, targetName)
                    : null;
            task.bindTarget(rangedTarget == null ? null : rangedTarget.getUUID(), ctx.capabilitySet().runtime());

            if (Boolean.FALSE.equals(task.getState(KEY_STARTED, Boolean.class))) {
                Long nextShotTick = task.getState(KEY_NEXT_SHOT_TICK, Long.class);
                if (nextShotTick != null && ctx.gameTime() < nextShotTick) {
                    if (rangedTarget != null) {
                        aimAtRangedTarget(player, rangedTarget, curHand, curReqHold);
                    } else if (targetPos != null) {
                        aimAtRangedPos(player, targetPos, curHand, curReqHold);
                    }
                    return false;
                }
                // 忠诚三叉戟连投：等待飞出的三叉戟返回背包（最长 100 tick = 5 秒），若回到其它格子则自动拉回主手第 0 格
                Long waitTridentUntil = task.getState(KEY_WAIT_TRIDENT_UNTIL, Long.class);
                if (waitTridentUntil != null) {
                    InteractionHand handCheck = task.getState(KEY_HAND, InteractionHand.class);
                    if (handCheck == null) {
                        handCheck = InteractionHand.MAIN_HAND;
                    }
                    boolean hasTridentInHand = player.getItemInHand(handCheck).is(net.minecraft.world.item.Items.TRIDENT);
                    if (!hasTridentInHand && handCheck == InteractionHand.MAIN_HAND) {
                        var inv = player.getInventory();
                        for (int i = 1; i < 36; i++) {
                            if (inv.getItem(i).is(net.minecraft.world.item.Items.TRIDENT)) {
                                var tmp = inv.getItem(0).copy();
                                inv.setItem(0, inv.getItem(i).copy());
                                inv.setItem(i, tmp);
                                inv.setSelectedSlot(0);
                                inv.setChanged();
                                hasTridentInHand = true;
                                break;
                            }
                        }
                    }
                    if (hasTridentInHand) {
                        task.putState(KEY_WAIT_TRIDENT_UNTIL, null);
                    } else if (ctx.gameTime() < waitTridentUntil) {
                        if (rangedTarget != null) {
                            aimAtRangedTarget(player, rangedTarget, curHand, curReqHold);
                        } else if (targetPos != null) {
                            aimAtRangedPos(player, targetPos, curHand, curReqHold);
                        }
                        return false;
                    } else {
                        task.markFailed("trident_not_returned: 等待忠诚三叉戟返回超时");
                        return true;
                    }
                }
                HandItemSwitcher.Session switcher = task.getState(KEY_SWITCH, HandItemSwitcher.Session.class);
                if (switcher != null && switcher.step(player, ctx.gameTime()) == HandItemSwitcher.Status.ROLLING) {
                    return false;
                }
                // 切槽完成后，若指定了远程目标则先确保有清晰视线，被墙遮挡时自动 3D A* 绕障走位
                if (targetName != null && !targetName.isEmpty()) {
                    if (rangedTarget == null) {
                        player.setSprinting(false);
                        task.markFailed("target_lost: 远程目标已消失或超出搜索范围");
                        return true;
                    }
                    if (!player.hasLineOfSight(rangedTarget)) {
                        Long deadline = task.getState(KEY_LOS_DEADLINE, Long.class);
                        if (deadline != null && ctx.gameTime() >= deadline) {
                            player.setSprinting(false);
                            task.markFailed("no_line_of_sight: 目标长时间不可见，放弃本发");
                            return true;
                        }
                        var follower = task.getState(KEY_PATH_FOLLOWER, LocalAStarPathfinder.PathFollower.class);
                        if (follower == null) {
                            follower = new LocalAStarPathfinder.PathFollower();
                            task.putState(KEY_PATH_FOLLOWER, follower);
                        }
                        follower.stepTowards(player, rangedTarget.position(), true, false, ctx.gameTime());
                        return false;
                    }
                    player.setSprinting(false);
                    aimAtRangedTarget(player, rangedTarget, curHand, curReqHold);
                } else if (targetPos != null) {
                    aimAtRangedPos(player, targetPos, curHand, curReqHold);
                }
                CapabilityResult res = beginUseNow(ctx, task, player, curHand, curReqHold);
                // 瞬时完成或失败则结束任务；若进入蓄力 ACCEPTED 则继续 tick 等待释放
                return res.status() != CapabilityResult.Status.ACCEPTED && task.finishWith(res);
            }
            // 蓄力过程中持续锁定远程目标，防止目标移动导致偏靶
            if (rangedTarget != null) {
                aimAtRangedTarget(player, rangedTarget, curHand, curReqHold);
            } else if (targetPos != null) {
                aimAtRangedPos(player, targetPos, curHand, curReqHold);
            }
            var usedItem = task.getState(KEY_USED_ITEM, net.minecraft.world.item.Item.class);
            String usedItemName = task.getState(KEY_USED_ITEM_NAME, String.class);
            if (usedItemName == null || usedItemName.isBlank()) {
                usedItemName = "物品";
            }
            Integer useDuration = task.getState(KEY_USE_DURATION, Integer.class);
            Integer lastRemaining = task.getState(KEY_LAST_REMAINING, Integer.class);
            boolean retryHold = Boolean.TRUE.equals(task.getState(KEY_RETRY_HOLD, Boolean.class));
            boolean crossbowFireNext = Boolean.TRUE.equals(task.getState(KEY_CROSSBOW_FIRE_NEXT, Boolean.class));

            // 持续使用期间实时核对目标手上的物品是否被移走或替换
            if (player.isUsingItem() && !retryHold && usedItem != null) {
                if (player.getUsedItemHand() != curHand || !player.getItemInHand(curHand).is(usedItem)) {
                    player.stopUsingItem();
                    task.markFailed("use_interrupted: 使用 " + usedItemName + " 中途物品已移走或变化");
                    return true;
                }
                lastRemaining = player.getUseItemRemainingTicks();
                task.putState(KEY_LAST_REMAINING, lastRemaining);
            }

            Long releaseTick = task.getState(KEY_RELEASE_TICK, Long.class);
            if (releaseTick == null || ctx.gameTime() >= releaseTick) {
                InteractionHand hand = task.getState(KEY_HAND, InteractionHand.class);
                if (hand == null) {
                    hand = InteractionHand.MAIN_HAND;
                }
                if (player.isUsingItem()) {
                    boolean finiteConsumable = !retryHold && !crossbowFireNext
                            && useDuration != null && useDuration > 0 && useDuration < 72000;
                    int remaining = player.getUseItemRemainingTicks();
                    player.releaseUsingItem();
                    if (finiteConsumable && remaining > 0) {
                        task.markFailed("use_incomplete: 使用 " + usedItemName + " 未达到完成时长即松手（剩余 " + remaining + " tick）");
                        return true;
                    }
                } else if (!retryHold && !isValidAutoComplete(player, hand, usedItem, useDuration, lastRemaining)) {
                    task.markFailed("use_interrupted: 使用 " + usedItemName + " 在完成前被中断（物品被移走或被打断）");
                    return true;
                }
                // 弩装填完成后自动补一次右键发射，避免只装填不射击
                if (crossbowFireNext) {
                    task.putState(KEY_CROSSBOW_FIRE_NEXT, Boolean.FALSE);
                    var stack = player.getItemInHand(hand);
                    if (stack.is(net.minecraft.world.item.Items.CROSSBOW)
                            && net.minecraft.world.item.CrossbowItem.isCharged(stack)) {
                        if (rangedTarget != null) {
                            aimAtRangedTarget(player, rangedTarget, hand, curReqHold);
                        } else if (targetPos != null) {
                            aimAtRangedPos(player, targetPos, hand, curReqHold);
                        }
                        player.swing(hand, true);
                        player.gameMode.useItem(player, player.level(), stack, hand);
                    }
                }
                int shotsLeft = task.getState(KEY_SHOTS_LEFT, Integer.class) != null
                        ? task.getState(KEY_SHOTS_LEFT, Integer.class) - 1 : 0;
                task.putState(KEY_SHOTS_LEFT, shotsLeft);
                if (shotsLeft > 0 && (targetName == null || targetName.isEmpty() || rangedTarget != null)) {
                    task.putState(KEY_STARTED, Boolean.FALSE);
                    task.putState(KEY_NEXT_SHOT_TICK, ctx.gameTime() + 4L);
                    task.putState(KEY_LOS_DEADLINE, ctx.gameTime() + 80L);
                    if (Boolean.TRUE.equals(task.getState(KEY_WAS_TRIDENT, Boolean.class))) {
                        task.putState(KEY_WAIT_TRIDENT_UNTIL, ctx.gameTime() + 100L);
                    }
                    return false;
                }
                return true;
            }
            if (!player.isUsingItem()) {
                // 举盾被打断（如斧头破盾、背面挨打或受击中断）：在剩余 hold_ticks 窗口内待冷却结束自动重试举盾
                if (retryHold) {
                    InteractionHand hand = task.getState(KEY_HAND, InteractionHand.class);
                    if (hand == null) {
                        hand = InteractionHand.MAIN_HAND;
                    }
                    var stack = player.getItemInHand(hand);
                    if (stack.isEmpty() || !stack.is(net.minecraft.world.item.Items.SHIELD)) {
                        task.markFailed("use_interrupted: 举盾中途盾牌已移走");
                        return true;
                    }
                    if (!player.getCooldowns().isOnCooldown(stack)) {
                        player.gameMode.useItem(player, player.level(), stack, hand);
                        if (!player.isUsingItem()) {
                            player.startUsingItem(hand);
                        }
                    }
                    return false;
                }
                if (!isValidAutoComplete(player, curHand, usedItem, useDuration, lastRemaining)) {
                    task.markFailed("use_interrupted: 使用 " + usedItemName + " 在完成前被中断（物品被移走或被打断）");
                }
                return true;
            } else if (retryHold && player.hurtTime > 0) {
                // 背面受未格挡伤害时强制刷新一次盾牌使用状态，避免客户端表现退出举盾
                InteractionHand hand = task.getState(KEY_HAND, InteractionHand.class);
                if (hand == null) {
                    hand = InteractionHand.MAIN_HAND;
                }
                var stack = player.getItemInHand(hand);
                if (!stack.isEmpty() && stack.is(net.minecraft.world.item.Items.SHIELD)
                        && !player.getCooldowns().isOnCooldown(stack)) {
                    player.startUsingItem(hand);
                }
            }
            return false;
        }

        /**
         * 校验有限时长使用物品（如喝奶、喝药水、进食）在提前退出 {@code isUsingItem()} 时是否属于正常完成。
         * 中途移走物品或被打断会令 {@code lastRemaining} 远大于 0，从而准确判定为失败。
         */
        private static boolean isValidAutoComplete(AngelFakePlayer player, InteractionHand hand,
                                                   net.minecraft.world.item.Item usedItem,
                                                   Integer useDuration, Integer lastRemaining) {
            boolean finiteUse = useDuration != null && useDuration > 0 && useDuration < 72000;
            boolean reachedEnd = lastRemaining != null && lastRemaining <= 2;
            if (!finiteUse || !reachedEnd) {
                return false;
            }
            if (usedItem == net.minecraft.world.item.Items.MILK_BUCKET && !player.getAbilities().instabuild) {
                return player.getItemInHand(hand).is(net.minecraft.world.item.Items.BUCKET);
            }
            return true;
        }

        @Override
        public void onCancel(AvatarRuntimeContext ctx, Task task) {
            AngelFakePlayer player = ctx.fakePlayer();
            if (player == null) {
                return;
            }
            if (player.isUsingItem()) {
                player.stopUsingItem();
            }
            player.setSprinting(false);
            HandItemSwitcher.Session switcher = task.getState(KEY_SWITCH, HandItemSwitcher.Session.class);
            if (switcher != null) {
                switcher.cancel(player);
            }
        }
    }

    private static final class KiteHandler implements CapabilityHandler.ControlsLook {
        private static final String KEY_TARGET_NAME = "kite_target_name";
        private static final String KEY_END_TICK = "kite_end_tick";
        private static final String KEY_JUMP_CRIT = "kite_jump_crit";
        private static final String KEY_UNTIL_DEAD = "kite_until_dead";
        private static final String KEY_PATH_FOLLOWER = "kite_path_follower";

        @Override
        public CapabilityResult start(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
            AngelFakePlayer player = ctx.fakePlayer();
            if (player == null) {
                return CapabilityResult.failed("假人未上线。");
            }
            String targetName = args.get("target") != null ? String.valueOf(args.get("target")).trim() : "";
            int duration = args.get("duration_ticks") instanceof Number n ? n.intValue() : 100;
            boolean jumpCrit = Boolean.TRUE.equals(args.get("jump_crit"));
            boolean untilDead = Boolean.TRUE.equals(args.get("until_dead"));
            LivingEntity initial = findTarget(player, 16.0D, targetName);
            if (initial == null) {
                return CapabilityResult.failed("16 格内未找到可战斗的目标"
                        + (targetName.isEmpty() ? "" : "：" + targetName)
                        + "（若目标过远，请先用 move 走近些）。");
            }
            task.putState(KEY_TARGET_NAME, targetName);
            task.bindTarget(initial.getUUID(), ctx.capabilitySet().runtime());
            task.putState(KEY_END_TICK, ctx.gameTime() + (untilDead ? 1200L : duration));
            task.putState(KEY_JUMP_CRIT, jumpCrit);
            task.putState(KEY_UNTIL_DEAD, untilDead);
            task.putState(KEY_PATH_FOLLOWER, new LocalAStarPathfinder.PathFollower());
            return CapabilityResult.accepted(task.uuid(),
                    "开始自动放风筝追战 " + initial.getName().getString()
                            + (untilDead ? "（直至击杀或目标脱离 16 格范围）" : ("（持续 " + duration + " tick）"))
                            + (jumpCrit ? "，含跳劈暴击" : "") + "。");
        }

        @Override
        public boolean tick(AvatarRuntimeContext ctx, Task task) {
            AngelFakePlayer player = ctx.fakePlayer();
            if (player == null || !player.isAlive()) {
                return true;
            }
            Long endTick = task.getState(KEY_END_TICK, Long.class);
            if (endTick != null && ctx.gameTime() >= endTick) {
                onCancel(ctx, task);
                return true;
            }
            String targetName = task.getState(KEY_TARGET_NAME, String.class);
            LivingEntity target = findTarget(player, 16.0D, targetName);
            task.bindTarget(target == null ? null : target.getUUID(), ctx.capabilitySet().runtime());
            if (target == null) {
                onCancel(ctx, task);
                return true;
            }

            double dx = player.getX() - target.getX();
            double dz = player.getZ() - target.getZ();
            double dist = Math.hypot(dx, dz);
            double eyeReach = eyeDistanceToBox(player.getEyePosition(), target.getBoundingBox());
            double maxReach = player.entityInteractionRange();
            float charge = player.getAttackStrengthScale(0.5F);
            double mobSpeed = target.getDeltaMovement().horizontalDistance();
            double bias = com.angelavatar.mods.config.AvatarConfig.behavior.kiteDistanceBias();
            // 仅在攻击蓄力冷却期且贴得过近时做拉扯后退；蓄力快满（>=0.85）或超出 3D 剑距时主动压上进身出刀
            double retreatDist = Math.max(1.6D, Math.min(2.4D, 1.9D + mobSpeed * 1.5D + bias));

            // 平滑面向目标
            float[] angles = GameInteractionHelper.computeLookAngles(player.getEyePosition(), target.getEyePosition());
            GameInteractionHelper.smoothLookTowards(player, angles[0], angles[1], 35.0F, 25.0F);

            int maxSafeFall = GameInteractionHelper.safeFallHeight(player);
            boolean jumpCrit = Boolean.TRUE.equals(task.getState(KEY_JUMP_CRIT, Boolean.class));
            boolean inCritJump = jumpCrit && !player.onGround();
            boolean shouldRetreat = !inCritJump && charge < 0.85F && eyeReach < retreatDist && dist > 0.01D;
            boolean needApproach = eyeReach > maxReach - 0.15D || (charge >= 0.85F && eyeReach > 2.45D);

            if (shouldRetreat) {
                player.setShiftKeyDown(false);
                double retreatSpeed = Math.max(0.15D, Math.min(0.22D, mobSpeed * 1.0D + 0.08D));
                double nx = dx / dist;
                double nz = dz / dist;
                boolean safeBack = GameInteractionHelper.isSafeStep(player.level(),
                        player.getX() + nx * 0.85D, player.getY(), player.getZ() + nz * 0.85D, maxSafeFall)
                        && GameInteractionHelper.isSafeStep(player.level(),
                        player.getX() + nx * 0.4D, player.getY(), player.getZ() + nz * 0.4D, maxSafeFall);
                if (safeBack) {
                    player.setDeltaMovement(nx * retreatSpeed, player.getDeltaMovement().y, nz * retreatSpeed);
                } else {
                    // 身后悬崖：先刹停后退惯性，再尝试左右安全横移
                    double lx = -nz;
                    double lz = nx;
                    if (GameInteractionHelper.isSafeStep(player.level(),
                            player.getX() + lx * 0.85D, player.getY(), player.getZ() + lz * 0.85D, maxSafeFall)) {
                        player.setDeltaMovement(lx * retreatSpeed, player.getDeltaMovement().y, lz * retreatSpeed);
                    } else if (GameInteractionHelper.isSafeStep(player.level(),
                            player.getX() - lx * 0.85D, player.getY(), player.getZ() - lz * 0.85D, maxSafeFall)) {
                        player.setDeltaMovement(-lx * retreatSpeed, player.getDeltaMovement().y, -lz * retreatSpeed);
                    } else {
                        player.setDeltaMovement(0.0D, player.getDeltaMovement().y, 0.0D);
                    }
                }
                if (player.horizontalCollision && player.onGround()) {
                    player.jumpFromGround();
                }
            } else if (needApproach && dist > 0.01D) {
                // 使用统一 PathFollower 3D A* 绕障追近（自动绕墙、爬梯、跳台阶、水中浮起）
                var follower = task.getState(KEY_PATH_FOLLOWER, LocalAStarPathfinder.PathFollower.class);
                if (follower == null) {
                    follower = new LocalAStarPathfinder.PathFollower();
                    task.putState(KEY_PATH_FOLLOWER, follower);
                }
                follower.stepTowards(player, target.position(), !player.hasLineOfSight(target), dist > 4.5D, ctx.gameTime());
            } else if (jumpCrit && !player.onGround() && (player.fallDistance > 0.0F || player.getDeltaMovement().y < -0.05D)
                    && eyeReach > 2.5D && dist > 0.01D) {
                player.setShiftKeyDown(false);
                // 跳劈下落瞬间若略超出剑距，轻微前倾贴近确保暴击命中
                double nx = -dx / dist;
                double nz = -dz / dist;
                player.setDeltaMovement(nx * 0.18D, player.getDeltaMovement().y, nz * 0.18D);
            } else {
                player.setShiftKeyDown(false);
            }

            // 按原版武器攻击蓄力条（>= 0.9）且在原版 3D 实体触及距离内（眼睛到目标 AABB 最近点 <= entityInteractionRange）触发挥砍
            // 跳劈严格等待真实下落段（!onGround && fallDistance > 0），100% 走原版自然暴击判定，不篡改 fallDistance
            boolean falling = !player.onGround() && player.fallDistance > 0.0F;
            if (eyeReach <= maxReach && charge >= 0.9F) {
                if (jumpCrit && player.onGround()) {
                    player.jumpFromGround();
                } else if (!jumpCrit || falling) {
                    player.swing(InteractionHand.MAIN_HAND, true);
                    player.attack(target);
                }
            }
            return false;
        }

        @Override
        public void onCancel(AvatarRuntimeContext ctx, Task task) {
            var follower = task.getState(KEY_PATH_FOLLOWER, LocalAStarPathfinder.PathFollower.class);
            if (follower != null) {
                follower.cancel();
            }
            AngelFakePlayer player = ctx.fakePlayer();
            if (player != null) {
                player.setSprinting(false);
                player.setShiftKeyDown(false);
            }
        }
    }

    /**
     * 疯狗攻击处理器：使出时公屏大喊技能名，持续锁定范围内最近的可攻击生物，
     * 3D A* 绕障贴脸连斩并无缝切换下一个最近目标，直至范围内清空或超时。
     */
    private static final class FrenzyAttackHandler implements CapabilityHandler.ControlsLook {
        private static final String KEY_TARGET_NAME = "frenzy_target_name";
        private static final String KEY_RADIUS = "frenzy_radius";
        private static final String KEY_END_TICK = "frenzy_end_tick";
        private static final String KEY_JUMP_CRIT = "frenzy_jump_crit";
        private static final String KEY_PATH_FOLLOWER = "frenzy_path_follower";

        @Override
        public CapabilityResult start(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
            AngelFakePlayer player = ctx.fakePlayer();
            if (player == null) {
                return CapabilityResult.failed("假人未上线。");
            }
            String targetName = args.get("target") != null ? String.valueOf(args.get("target")).trim() : "";
            double radius = args.get("radius") instanceof Number n ? Math.max(3.0D, Math.min(24.0D, n.doubleValue())) : 16.0D;
            int duration = args.get("duration_ticks") instanceof Number n ? Math.max(40, Math.min(2400, n.intValue())) : 600;
            boolean jumpCrit = Boolean.TRUE.equals(args.get("jump_crit"));

            LivingEntity initial = findFrenzyTarget(player, radius, targetName);
            if (initial == null) {
                return CapabilityResult.failed(String.format("%.0f 格内未找到可攻击的目标%s，无法发动疯狗攻击。",
                        radius, targetName.isEmpty() ? "" : "：" + targetName));
            }

            // 发动技能时公屏大喊技能名
            var server = player.level().getServer();
            if (server != null) {
                String speaker = player.getDisplayName().getString();
                server.getPlayerList().broadcastSystemMessage(
                        net.minecraft.network.chat.Component.literal("<" + speaker + "> 疯狗攻击！"),
                        false
                );
            }

            task.putState(KEY_TARGET_NAME, targetName);
            task.bindTarget(initial.getUUID(), ctx.capabilitySet().runtime());
            task.putState(KEY_RADIUS, radius);
            task.putState(KEY_END_TICK, ctx.gameTime() + duration);
            task.putState(KEY_JUMP_CRIT, jumpCrit);
            task.putState(KEY_PATH_FOLLOWER, new LocalAStarPathfinder.PathFollower());
            return CapabilityResult.accepted(task.uuid(),
                    "已发动【疯狗攻击】！锁定最近目标 " + initial.getName().getString() + " 并持续清场...");
        }

        @Override
        public boolean tick(AvatarRuntimeContext ctx, Task task) {
            AngelFakePlayer player = ctx.fakePlayer();
            if (player == null || !player.isAlive()) {
                return true;
            }
            Long endTick = task.getState(KEY_END_TICK, Long.class);
            if (endTick != null && ctx.gameTime() >= endTick) {
                onCancel(ctx, task);
                return true;
            }
            String targetName = task.getState(KEY_TARGET_NAME, String.class);
            Double radiusObj = task.getState(KEY_RADIUS, Double.class);
            double radius = radiusObj != null ? radiusObj : 16.0D;
            boolean jumpCrit = Boolean.TRUE.equals(task.getState(KEY_JUMP_CRIT, Boolean.class));

            LivingEntity target = findFrenzyTarget(player, radius, targetName == null ? "" : targetName);
            task.bindTarget(target == null ? null : target.getUUID(), ctx.capabilitySet().runtime());
            if (target == null) {
                onCancel(ctx, task);
                return true;
            }

            Vec3 eye = player.getEyePosition();
            double eyeReach = eyeDistanceToBox(eye, target.getBoundingBox());
            double maxReach = player.entityInteractionRange();

            float[] angles = GameInteractionHelper.computeLookAngles(eye, target.getEyePosition());
            GameInteractionHelper.smoothLookTowards(player, angles[0], angles[1], 45.0F, 32.0F);

            if (eyeReach > maxReach) {
                double dist = player.position().distanceTo(target.position());
                var follower = task.getState(KEY_PATH_FOLLOWER, LocalAStarPathfinder.PathFollower.class);
                if (follower == null) {
                    follower = new LocalAStarPathfinder.PathFollower();
                    task.putState(KEY_PATH_FOLLOWER, follower);
                }
                follower.stepTowards(player, target.position(), !player.hasLineOfSight(target), dist > 4.5D, ctx.gameTime());
                return false;
            }

            player.setSprinting(false);
            player.setShiftKeyDown(false);
            float charge = player.getAttackStrengthScale(0.5F);
            boolean falling = !player.onGround() && player.fallDistance > 0.0F;
            if (charge >= 0.9F) {
                if (jumpCrit && player.onGround()) {
                    player.jumpFromGround();
                } else if (!jumpCrit || falling) {
                    player.swing(InteractionHand.MAIN_HAND, true);
                    player.attack(target);
                }
            }
            return false;
        }

        @Override
        public void onCancel(AvatarRuntimeContext ctx, Task task) {
            var follower = task.getState(KEY_PATH_FOLLOWER, LocalAStarPathfinder.PathFollower.class);
            if (follower != null) {
                follower.cancel();
            }
            AngelFakePlayer player = ctx.fakePlayer();
            if (player != null) {
                player.setSprinting(false);
                player.setShiftKeyDown(false);
            }
        }

        private static LivingEntity findFrenzyTarget(AngelFakePlayer player, double radius, String targetName) {
            Vec3 eye = player.getEyePosition();
            AABB searchBox = new AABB(eye, eye).inflate(radius + 1.5D);
            boolean allowPvp = com.angelavatar.mods.config.AvatarConfig.effectiveEnablePvp(player.getPlayerId());
            boolean indiscriminate = targetName == null || targetName.isBlank();
            return player.level().getEntitiesOfClass(
                            LivingEntity.class,
                            searchBox,
                            e -> {
                                if (e == player || !e.isAlive()) {
                                    return false;
                                }
                                if (eyeDistanceToBox(eye, e.getBoundingBox()) > radius) {
                                    return false;
                                }
                                // 无差别清场默认不伤队友假人，且遵循 enable_pvp 开关不打普通玩家
                                if (e instanceof AngelFakePlayer && indiscriminate) {
                                    return false;
                                }
                                if (e instanceof net.minecraft.world.entity.player.Player
                                        && !(e instanceof AngelFakePlayer)
                                        && !allowPvp) {
                                    return false;
                                }
                                return true;
                            }
                    ).stream()
                    .filter(e -> matchesEntityTarget(e, targetName))
                    .min(Comparator.comparingDouble(e -> eyeDistanceToBox(eye, e.getBoundingBox())))
                    .orElse(null);
        }
    }

    private static final java.util.concurrent.ConcurrentHashMap<java.util.UUID, Float> ACTIVE_KILL_AURA_DAMAGE_SCALE =
            new java.util.concurrent.ConcurrentHashMap<>();

    /** 查询指定攻击者当前是否处于杀戮光环单次攻击结算中，返回对应的伤害倍率（未命中返回 null）。 */
    public static Float getActiveKillAuraDamageScale(java.util.UUID attackerUuid) {
        return attackerUuid != null ? ACTIVE_KILL_AURA_DAMAGE_SCALE.get(attackerUuid) : null;
    }

    /**
     * 杀戮光环处理器：发动前公屏大喊，高速旋转（视觉悬浮 0.2 格）并按可配置频率连点左键；
     * 16 格内有可攻击目标时自动追击贴近，攻击受可配置伤害倍率削减并禁用首刀满蓄力与跳劈暴击。
     * 单次点击仅命中 1 个目标，对多人服务端无额外负载——不强，但很好玩。
     */
    private static final class KillAuraHandler implements CapabilityHandler.ControlsLook {
        private static final String KEY_START_TICK = "ka_start_tick";
        private static final String KEY_END_TICK = "ka_end_tick";
        private static final String KEY_SPIN_SPEED = "ka_spin_speed";
        private static final String KEY_CLICK_INTERVAL = "ka_click_interval";
        private static final String KEY_DAMAGE_SCALE = "ka_damage_scale";
        private static final String KEY_YAW = "ka_yaw";
        private static final String KEY_RR_INDEX = "ka_rr_index";
        private static final String KEY_PATH_FOLLOWER = "ka_path_follower";
        private static final double CHASE_RADIUS = 16.0D;

        @Override
        public CapabilityResult start(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
            AngelFakePlayer player = ctx.fakePlayer();
            if (player == null) {
                return CapabilityResult.failed("假人未上线。");
            }
            var behavior = com.angelavatar.mods.config.AvatarConfig.effectiveBehavior(player.getPlayerId());
            int duration = args.get("duration_ticks") instanceof Number n
                    ? Math.max(20, Math.min(600, n.intValue())) : 100;
            float spinSpeed = args.get("spin_speed") instanceof Number n
                    ? Math.max(15.0F, Math.min(165.0F, n.floatValue()))
                    : (float) Math.max(15.0D, Math.min(165.0D, behavior.killAuraSpinSpeed()));
            int clickInterval = args.get("click_interval_ticks") instanceof Number n
                    ? Math.max(1, Math.min(10, n.intValue()))
                    : Math.max(1, Math.min(10, behavior.killAuraClickIntervalTicks()));
            float damageScale = args.get("damage_scale") instanceof Number n
                    ? Math.max(0.1F, Math.min(1.0F, n.floatValue()))
                    : (float) Math.max(0.1D, Math.min(1.0D, behavior.killAuraDamageScale()));

            // 发动瞬间先清空攻击蓄力，防止第一刀打出满蓄力高伤
            player.resetAttackStrengthTicker();

            var server = player.level().getServer();
            if (server != null) {
                String speaker = player.getDisplayName().getString();
                server.getPlayerList().broadcastSystemMessage(
                        net.minecraft.network.chat.Component.literal("<" + speaker + "> rua～杀～戮～光～环～"),
                        false
                );
            }

            long now = ctx.gameTime();
            float initialYaw = player.getYRot();
            task.putState(KEY_START_TICK, now);
            task.putState(KEY_END_TICK, now + duration);
            task.putState(KEY_SPIN_SPEED, spinSpeed);
            task.putState(KEY_CLICK_INTERVAL, clickInterval);
            task.putState(KEY_DAMAGE_SCALE, damageScale);
            task.putState(KEY_YAW, initialYaw);
            task.putState(KEY_RR_INDEX, 0);
            task.putState(KEY_PATH_FOLLOWER, new LocalAStarPathfinder.PathFollower());
            com.angelavatar.mods.network.AngelNetwork.broadcastKillAuraVisual(
                    player, true, spinSpeed, initialYaw, duration);
            return CapabilityResult.accepted(task.uuid(),
                    String.format(java.util.Locale.ROOT,
                            "已发动【杀戮光环】！高速旋转追击连点（%d tick，转速 %.0f°/t，间隔 %d tick，伤害 %.0f%%）...",
                            duration, spinSpeed, clickInterval, damageScale * 100.0F));
        }

        @Override
        public boolean tick(AvatarRuntimeContext ctx, Task task) {
            AngelFakePlayer player = ctx.fakePlayer();
            if (player == null || !player.isAlive()) {
                onCancel(ctx, task);
                return true;
            }
            Long endTick = task.getState(KEY_END_TICK, Long.class);
            if (endTick != null && ctx.gameTime() >= endTick) {
                onCancel(ctx, task);
                return true;
            }

            // 有可攻击目标且超出近战触及距离时自动追击贴近；已在近战范围或无目标时原地转圈
            LivingEntity chaseTarget = findKillAuraChaseTarget(player, CHASE_RADIUS);
            double maxReach = player.entityInteractionRange();
            if (chaseTarget != null) {
                double eyeReach = eyeDistanceToBox(player.getEyePosition(), chaseTarget.getBoundingBox());
                if (eyeReach > maxReach - 0.2D) {
                    double dist = player.position().distanceTo(chaseTarget.position());
                    var follower = task.getState(KEY_PATH_FOLLOWER, LocalAStarPathfinder.PathFollower.class);
                    if (follower == null) {
                        follower = new LocalAStarPathfinder.PathFollower();
                        task.putState(KEY_PATH_FOLLOWER, follower);
                    }
                    follower.stepTowards(player, chaseTarget.position(),
                            !player.hasLineOfSight(chaseTarget), dist > 4.5D, ctx.gameTime());
                } else {
                    player.setSprinting(false);
                    player.setShiftKeyDown(false);
                }
            } else {
                player.setSprinting(false);
                player.setShiftKeyDown(false);
            }

            // 在步进之后强制覆写朝向，确保边追击边保持头身一致的高速旋转
            Float spinObj = task.getState(KEY_SPIN_SPEED, Float.class);
            float spinSpeed = spinObj != null ? spinObj : 75.0F;
            Float yawObj = task.getState(KEY_YAW, Float.class);
            float nextYaw = net.minecraft.util.Mth.wrapDegrees((yawObj != null ? yawObj : player.getYRot()) + spinSpeed);
            GameInteractionHelper.applyLook(player, nextYaw, 0.0F);
            task.putState(KEY_YAW, nextYaw);

            Long startObj = task.getState(KEY_START_TICK, Long.class);
            long startTick = startObj != null ? startObj : ctx.gameTime();
            Integer intervalObj = task.getState(KEY_CLICK_INTERVAL, Integer.class);
            int clickInterval = Math.max(1, intervalObj != null ? intervalObj : 1);
            Float dmgScaleObj = task.getState(KEY_DAMAGE_SCALE, Float.class);
            float damageScale = dmgScaleObj != null ? Math.max(0.1F, Math.min(1.0F, dmgScaleObj)) : 0.5F;

            if ((ctx.gameTime() - startTick) % clickInterval == 0L) {
                player.swing(InteractionHand.MAIN_HAND, true);
                List<LivingEntity> targets = findKillAuraTargets(player);
                if (!targets.isEmpty()) {
                    Integer rrObj = task.getState(KEY_RR_INDEX, Integer.class);
                    int rr = rrObj != null ? rrObj : 0;
                    LivingEntity target = targets.get(Math.floorMod(rr, targets.size()));
                    task.putState(KEY_RR_INDEX, rr + 1);
                    // 清除下落距离防止追击跳劈触发 1.5x 暴击，并挂载瞬时伤害倍率削减每刀伤害
                    player.fallDistance = 0.0F;
                    ACTIVE_KILL_AURA_DAMAGE_SCALE.put(player.getUUID(), damageScale);
                    try {
                        player.attack(target);
                    } finally {
                        ACTIVE_KILL_AURA_DAMAGE_SCALE.remove(player.getUUID());
                    }
                } else {
                    // 模拟原版左键挥空同样重置武器攻击冷却，防止空转攒出满蓄力违背连点器设定
                    player.resetAttackStrengthTicker();
                }
            }
            return false;
        }

        @Override
        public void onCancel(AvatarRuntimeContext ctx, Task task) {
            var follower = task.getState(KEY_PATH_FOLLOWER, LocalAStarPathfinder.PathFollower.class);
            if (follower != null) {
                follower.cancel();
            }
            AngelFakePlayer player = ctx.fakePlayer();
            if (player != null) {
                player.setSprinting(false);
                player.setShiftKeyDown(false);
                com.angelavatar.mods.network.AngelNetwork.broadcastKillAuraVisual(
                        player, false, 0.0F, player.getYRot(), 0);
            }
        }

        private static LivingEntity findKillAuraChaseTarget(AngelFakePlayer player, double radius) {
            Vec3 eye = player.getEyePosition();
            AABB searchBox = new AABB(eye, eye).inflate(radius + 1.5D);
            boolean allowPvp = com.angelavatar.mods.config.AvatarConfig.effectiveEnablePvp(player.getPlayerId());
            return player.level().getEntitiesOfClass(
                    LivingEntity.class,
                    searchBox,
                    e -> {
                        if (e == player || !e.isAlive()) {
                            return false;
                        }
                        if (eyeDistanceToBox(eye, e.getBoundingBox()) > radius) {
                            return false;
                        }
                        if (e instanceof AngelFakePlayer) {
                            return false;
                        }
                        if (e instanceof net.minecraft.world.entity.player.Player && !allowPvp) {
                            return false;
                        }
                        return true;
                    }
            ).stream()
                    .min(Comparator.comparingDouble(e -> eyeDistanceToBox(eye, e.getBoundingBox())))
                    .orElse(null);
        }

        private static List<LivingEntity> findKillAuraTargets(AngelFakePlayer player) {
            Vec3 eye = player.getEyePosition();
            double maxReach = player.entityInteractionRange();
            AABB searchBox = new AABB(eye, eye).inflate(maxReach + 1.0D);
            boolean allowPvp = com.angelavatar.mods.config.AvatarConfig.effectiveEnablePvp(player.getPlayerId());
            return player.level().getEntitiesOfClass(
                    LivingEntity.class,
                    searchBox,
                    e -> {
                        if (e == player || !e.isAlive()) {
                            return false;
                        }
                        if (eyeDistanceToBox(eye, e.getBoundingBox()) > maxReach) {
                            return false;
                        }
                        if (e instanceof AngelFakePlayer) {
                            return false;
                        }
                        if (e instanceof net.minecraft.world.entity.player.Player && !allowPvp) {
                            return false;
                        }
                        return true;
                    }
            );
        }
    }
}
