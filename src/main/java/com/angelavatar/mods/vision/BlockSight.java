package com.angelavatar.mods.vision;

import java.util.ArrayList;
import java.util.List;

import com.angelavatar.mods.config.TelemetryConfig;
import com.angelavatar.mods.entity.AngelFakePlayer;
import com.angelavatar.mods.vision.SightSummary.Rank;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.neoforged.neoforge.common.Tags;

/** 仅由在线假人的主线程采样入口调用。准星、扇面和脚边检查共享一次观察。 */
public final class BlockSight {
    public record Ore(String block, int x, int y, int z) {}
    public record Sample(String summary, List<Ore> ores) {}

    private final List<Ore> ores = new ArrayList<>();
    private final ServerLevel level;
    private final Vec3 eye;
    private final CollisionContext context;
    private final SightSummary summary;
    private BlockPos focusPos;

    private BlockSight(AngelFakePlayer player, Vec3 look) {
        level = player.level();
        eye = player.getEyePosition();
        context = CollisionContext.of(player);
        summary = new SightSummary(look.x, look.z, player.getYRot());
    }

    public static Sample scan(AngelFakePlayer player, TelemetryConfig.Sight config) {
        Vec3 look = player.getLookAngle();
        var scan = new BlockSight(player, look);
        scan.cast(look, config.focusRange(), true);
        for (int row = -1; row <= 1; row++) {
            float pitch = Math.clamp(player.getXRot() + row * 20f, -90f, 90f);
            for (int col = 0; col < config.columns(); col++) {
                float yaw = player.getYRot() - 45f + 90f * col / (config.columns() - 1);
                scan.cast(Vec3.directionFromRotation(pitch, yaw), config.fanRange(), false);
            }
        }
        var feet = player.blockPosition();
        var front = player.getDirection();
        scan.check(feet.below(), "脚下", false);
        scan.check(feet.relative(front), "前方", true);
        scan.check(feet.relative(front.getOpposite()), "身后", true);
        scan.check(feet.relative(front.getCounterClockWise()), "左侧", true);
        scan.check(feet.relative(front.getClockWise()), "右侧", true);
        return new Sample(scan.summary.render(3 * config.columns(), config.maxKinds()), List.copyOf(scan.ores));
    }

    private void cast(Vec3 dir, double range, boolean focus) {
        Vec3 end = eye.add(dir.x * range, dir.y * range, dir.z * range);
        // 只检查射线经过的区块范围，避免 clip 在区块边缘同步加载地形。
        int x = (int) Math.floor(eye.x), z = (int) Math.floor(eye.z);
        int ex = (int) Math.floor(end.x), ez = (int) Math.floor(end.z);
        for (int cx = Math.min(x, ex) >> 4; cx <= Math.max(x, ex) >> 4; cx++) {
            for (int cz = Math.min(z, ez) >> 4; cz <= Math.max(z, ez) >> 4; cz++) {
                if (!level.getChunkSource().hasChunk(cx, cz)) return;
            }
        }
        var hit = level.clip(new ClipContext(eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.ANY, context));
        if (hit.getType() == HitResult.Type.MISS) return;
        var state = level.getBlockState(hit.getBlockPos());
        String id = id(state);
        // 只记录实际射线首个命中，在短句截断之前保留矿石，脚下定点检查不参与。
        if (state.is(BlockTags.DIAMOND_ORES) || state.is(BlockTags.IRON_ORES) || state.is(BlockTags.GOLD_ORES)
                || state.is(Tags.Blocks.ORES_DIAMOND) || state.is(Tags.Blocks.ORES_IRON) || state.is(Tags.Blocks.ORES_GOLD)) {
            var pos = hit.getBlockPos();
            ores.add(new Ore(id, pos.getX(), pos.getY(), pos.getZ()));
        }
        if (focus) {
            focusPos = hit.getBlockPos();
            summary.focus(id, danger(state));
        } else {
            Vec3 p = hit.getLocation();
            summary.fan(id, rank(state), p.x - eye.x, p.y - eye.y, p.z - eye.z, hit.getBlockPos().equals(focusPos));
        }
    }

    private void check(BlockPos pos, String where, boolean adjacent) {
        if (!level.isLoaded(pos)) return;
        var state = level.getBlockState(pos);
        if (danger(state) || state.getFluidState().is(FluidTags.WATER)) {
            summary.foot(where, state.getFluidState().is(FluidTags.WATER) ? "minecraft:water" : id(state));
        } else if (adjacent && state.isAir() && level.getBlockState(pos.below()).isAir()
                && level.getBlockState(pos.below(2)).isAir() && level.getBlockState(pos.below(3)).isAir()) {
            summary.foot(where, "悬崖");
        }
    }

    private static boolean danger(BlockState state) {
        return state.getFluidState().is(FluidTags.LAVA) || state.is(Blocks.CACTUS)
                || state.is(Blocks.SWEET_BERRY_BUSH) || state.is(BlockTags.FIRE)
                || (state.is(BlockTags.CAMPFIRES) && state.getValueOrElse(BlockStateProperties.LIT, true));
    }

    private static Rank rank(BlockState state) {
        if (danger(state)) return Rank.DANGER;
        if (state.hasBlockEntity() || state.is(Tags.Blocks.CHESTS) || state.is(BlockTags.BEDS)
                || state.is(BlockTags.DOORS) || state.is(BlockTags.PORTALS) || state.is(BlockTags.CAMPFIRES)
                || state.is(Blocks.CRAFTING_TABLE) || state.is(Tags.Blocks.PLAYER_WORKSTATIONS_FURNACES))
            return Rank.FACILITY;
        if (state.is(Tags.Blocks.ORES) || state.is(BlockTags.LOGS) || state.is(Blocks.WATER))
            return Rank.RESOURCE;
        return Rank.OTHER;
    }

    private static String id(BlockState state) {
        return BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
    }
}
