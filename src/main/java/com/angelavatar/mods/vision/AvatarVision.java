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
 * 假人的一次观察。服务端主线程上创建，在同一批判定中复用，移动、改变观察方位或切换世界后重新创建。
 * 创建观察时登记一次低优先级水平转向。视锥立即按指定方位生效，判定多个目标不会重复推进转向。
 * 仅需无副作用的几何判定时使用 {@link ViewFrustum}。
 * 遮挡采用方块的 VISUAL 形状，不考虑其他实体遮挡、流体表面、光照和雾。
 */
public final class AvatarVision {
    public static final double DEFAULT_RANGE = 16;
    /** 沿用原先 16:9 画幅、70° 垂直视场换算出的水平全角，仅用于水平判定。 */
    public static final double DEFAULT_HORIZONTAL_FOV = 102.44785777798826;

    private final AngelFakePlayer observer;
    private final Level level;
    private final Vec3 eye;
    private final ViewFrustum frustum;
    private final CollisionContext context;

    /** 指定绝对中心方位角。正北 0°，顺时针为正。 */
    public AvatarVision(AngelFakePlayer observer, double bearing) {
        this(observer, bearing, DEFAULT_HORIZONTAL_FOV, DEFAULT_RANGE);
    }

    /** 绝对中心方位角、水平全角（度），三维视距（格）。 */
    public AvatarVision(AngelFakePlayer observer, double bearing, double horizontalFov, double range) {
        this.observer = observer;
        level = observer.level();
        eye = observer.getEyePosition();
        frustum = new ViewFrustum(eye, bearing, horizontalFov, range);
        context = CollisionContext.of(observer);
        observer.requestVisionTurn(frustum.bearing());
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
