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

    public static final int ID_INTERACT_BLOCK = 0x00300001;
    public static final int ID_ATTACK = 0x00300002;
    public static final int ID_USE_ITEM = 0x00300003;

    private InteractionCapabilities() {
    }

    public static void registerAll(CapabilityRegistry registry) {
        registry.register(new Capability(
                ID_INTERACT_BLOCK,
                "interact_block",
                "交互/右键点击指定坐标的方块（如门、按钮、拉杆等）",
                CapabilityChannel.HAND,
                true,
                true,
                10,
                List.of(
                        ParamSchema.required("x", ParamSchema.ParamType.INT, "-30000000..30000000"),
                        ParamSchema.required("y", ParamSchema.ParamType.INT, "-64..320"),
                        ParamSchema.required("z", ParamSchema.ParamType.INT, "-30000000..30000000")
                ),
                InteractionCapabilities::handleInteractBlock
        ));

        registry.register(new Capability(
                ID_ATTACK,
                "attack",
                "攻击指定名称或 4.5 格内距离最近的生物实体",
                CapabilityChannel.HAND,
                true,
                true,
                10,
                List.of(
                        ParamSchema.optional("target", ParamSchema.ParamType.STRING, "", "len:0..64")
                ),
                InteractionCapabilities::handleAttack
        ));

        registry.register(new Capability(
                ID_USE_ITEM,
                "use_item",
                "右键使用主手或副手当前持有的物品",
                CapabilityChannel.HAND,
                true,
                true,
                10,
                List.of(
                        ParamSchema.optional("hand", ParamSchema.ParamType.ENUM, "main", "main|off")
                ),
                InteractionCapabilities::handleUseItem
        ));
    }

    private static CapabilityResult handleInteractBlock(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
        AngelFakePlayer player = ctx.fakePlayer();
        if (player == null) {
            return CapabilityResult.failed("假人未上线。");
        }
        int x = ((Number) args.get("x")).intValue();
        int y = ((Number) args.get("y")).intValue();
        int z = ((Number) args.get("z")).intValue();
        BlockPos pos = new BlockPos(x, y, z);
        if (player.distanceToSqr(Vec3.atCenterOf(pos)) > 36.0D) {
            return CapabilityResult.failed("目标方块距离过远（超过 6 格）。");
        }
        Level level = player.level();
        BlockHitResult hit = new BlockHitResult(Vec3.atCenterOf(pos), Direction.UP, pos, false);
        player.swing(InteractionHand.MAIN_HAND, true);
        player.gameMode.useItemOn(player, level, player.getMainHandItem(), InteractionHand.MAIN_HAND, hit);
        return CapabilityResult.success("已交互方块 (" + x + ", " + y + ", " + z + ")。");
    }

    private static CapabilityResult handleAttack(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
        AngelFakePlayer player = ctx.fakePlayer();
        if (player == null) {
            return CapabilityResult.failed("假人未上线。");
        }
        Object rawTarget = args.get("target");
        String targetName = rawTarget != null ? String.valueOf(rawTarget).trim() : "";

        AABB box = player.getBoundingBox().inflate(4.5D);
        List<LivingEntity> candidates = player.level().getEntitiesOfClass(
                LivingEntity.class,
                box,
                e -> e != player && e.isAlive()
        );
        LivingEntity chosen = candidates.stream()
                .filter(e -> targetName.isEmpty() || e.getName().getString().equalsIgnoreCase(targetName))
                .min(Comparator.comparingDouble(e -> e.distanceToSqr(player)))
                .orElse(null);

        if (chosen == null) {
            return CapabilityResult.failed("4.5 格内未找到可攻击的目标" + (targetName.isEmpty() ? "" : "：" + targetName) + "。");
        }
        player.swing(InteractionHand.MAIN_HAND, true);
        player.attack(chosen);
        return CapabilityResult.success("已攻击 " + chosen.getName().getString() + "。");
    }

    private static CapabilityResult handleUseItem(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
        AngelFakePlayer player = ctx.fakePlayer();
        if (player == null) {
            return CapabilityResult.failed("假人未上线。");
        }
        String handStr = String.valueOf(args.getOrDefault("hand", "main"));
        InteractionHand hand = "off".equalsIgnoreCase(handStr) ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND;
        player.swing(hand, true);
        player.gameMode.useItem(player, player.level(), player.getItemInHand(hand), hand);
        return CapabilityResult.success("已使用 " + (hand == InteractionHand.OFF_HAND ? "副手" : "主手") + " 物品。");
    }
}
