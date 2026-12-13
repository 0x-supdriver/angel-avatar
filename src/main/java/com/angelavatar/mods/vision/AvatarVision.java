package com.angelavatar.mods.vision;

import java.util.function.BiPredicate;

import com.angelavatar.mods.entity.AngelFakePlayer;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;

/**
 * 假人的一次观察。服务端主线程上创建，在同一批判定中复用，移动、转头或切换世界后重新创建。
 * 仅判断空间可见性，不注册事件、不扫描周边、不改变原语的交互距离或寻路规则。
 * 遮挡采用方块的 VISUAL 形状，不考虑其他实体遮挡、流体表面、光照和雾。
 */
public final class AvatarVision {
    public static final double DEFAULT_RANGE = 16;
    public static final double DEFAULT_VERTICAL_FOV = 70;
    public static final double DEFAULT_HORIZONTAL_FOV = Math.toDegrees(
            2 * Math.atan(Math.tan(Math.toRadians(DEFAULT_VERTICAL_FOV / 2)) * 16 / 9));

    private final AngelFakePlayer observer;
    private final Level level;
    private final Vec3 eye;
    private final ViewFrustum frustum;
    private final CollisionContext context;

    public AvatarVision(AngelFakePlayer observer) {
        this(observer, DEFAULT_HORIZONTAL_FOV, DEFAULT_VERTICAL_FOV, DEFAULT_RANGE);
    }

    /** 水平全角、垂直全角（度），视距（格）。 */
    public AvatarVision(AngelFakePlayer observer, double horizontalFov, double verticalFov, double range) {
        this.observer = observer;
        level = observer.level();
        eye = observer.getEyePosition();
        frustum = new ViewFrustum(eye, observer.getYHeadRot(), observer.getXRot(), horizontalFov, verticalFov, range);
        context = CollisionContext.of(observer);
    }

    public ViewFrustum frustum() { return frustum; }

    /** 世界空间中的点。判断实体或方块请使用对应重载，以便处理目标自身和局部可见。 */
    public boolean canSee(Vec3 point) {
        return frustum.contains(point) && clearTo(point, null);
    }

    public boolean canSee(Entity target) {
        if (target == observer || target.level() != level || target.isRemoved()
                || target.isSpectator() || target.isInvisibleTo(observer)) return false;
        return frustum.visible(target.getBoundingBox(), target.getEyePosition(), point -> clearTo(point, null));
    }

    /** 按可选中轮廓的各个子盒采样，空气和没有轮廓的方块不作为目标。 */
    public boolean canSee(BlockPos pos) {
        if (!level.isLoaded(pos)) return false;
        var state = level.getBlockState(pos);
        if (state.isAir()) return false;
        var shape = state.getShape(level, pos, context);
        if (shape.isEmpty() || !frustum.mayIntersect(shape.bounds().move(pos))) return false;
        for (var part : shape.toAabbs()) {
            if (frustum.visible(part.move(pos), null, point -> clearTo(point, pos))) return true;
        }
        return false;
    }

    private boolean clearTo(Vec3 point, BlockPos target) {
        return clearPath(eye, point, target, this::blocksView);
    }

    private boolean blocksView(BlockPos pos, Vec3 point) {
        if (!level.isLoaded(pos)) return true;
        var state = level.getBlockState(pos);
        if (state.isAir()) return false;
        return state.getVisualShape(level, pos, context).clip(eye, point, pos) != null;
    }

    /** 原版体素遍历。目标方块自身不遮挡它的采样点，途经未加载区段则按遮挡处理。 */
    static boolean clearPath(Vec3 eye, Vec3 point, BlockPos target, BiPredicate<BlockPos, Vec3> blocked) {
        return BlockGetter.traverseBlocks(eye, point, target, (goal, pos) -> {
            if (pos.equals(goal)) return Boolean.TRUE;
            return blocked.test(pos, point) ? Boolean.FALSE : null;
        }, ignored -> Boolean.TRUE);
    }
}
