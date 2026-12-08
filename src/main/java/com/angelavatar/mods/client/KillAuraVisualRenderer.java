package com.angelavatar.mods.client;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.util.Mth;
import net.neoforged.neoforge.client.event.RenderPlayerEvent;

import com.angelavatar.mods.network.AngelNetwork;

/**
 * 杀戮光环客户端纯视觉增强渲染器：
 * <ul>
 *   <li>使用客户端连续时钟 + {@code partialTick} 直接驱动 {@code AvatarRenderState.bodyRot} 并将头部相对偏转 {@code yRot} 置 0，
 *       根治原版客户端 {@code tickHeadTurn} 身体滞后与跨 ±180° 网络插值鬼畜抖动；</li>
 *   <li>在 {@code RenderPlayerEvent.Pre/Post} 期间将渲染矩阵垂直抬升 0.2 格营造“悬浮光环”感，
 *       完全不修改服务端实体位置、碰撞箱、{@code onGround}、寻路或攻击判定。</li>
 * </ul>
 */
public final class KillAuraVisualRenderer {

    private static final double HOVER_OFFSET_Y = 0.2D;

    private record SpinVisual(long startGameTime, long expireGameTime, float baseYaw, float spinSpeed) {
    }

    private static final Map<Integer, SpinVisual> ACTIVE_VISUALS = new ConcurrentHashMap<>();

    /** 记录同帧 RenderPlayerEvent.Pre 中压栈的实体 ID，供 Post 精确配对 popPose。 */
    private static final Deque<Integer> PUSHED_ENTITIES = new ArrayDeque<>();

    private KillAuraVisualRenderer() {
    }

    public static void onVisualPacket(AngelNetwork.KillAuraVisualPayload payload) {
        if (!payload.active()) {
            ACTIVE_VISUALS.remove(payload.entityId());
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        long now = mc.level != null ? mc.level.getGameTime() : 0L;
        int dur = Math.max(20, Math.min(620, payload.durationTicks() + 10));
        ACTIVE_VISUALS.put(payload.entityId(),
                new SpinVisual(now, now + dur, payload.baseYaw(), payload.spinSpeed()));
    }

    public static void onRenderPlayerPre(RenderPlayerEvent.Pre<?> event) {
        AvatarRenderState state = event.getRenderState();
        SpinVisual visual = ACTIVE_VISUALS.get(state.id);
        if (visual == null) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            ACTIVE_VISUALS.clear();
            return;
        }
        long now = mc.level.getGameTime();
        if (now >= visual.expireGameTime()) {
            ACTIVE_VISUALS.remove(state.id);
            return;
        }
        float elapsedTicks = Math.max(0L, now - visual.startGameTime()) + event.getPartialTick();
        float syncedYaw = Mth.wrapDegrees(visual.baseYaw() + elapsedTicks * visual.spinSpeed());
        // 锁定 bodyRot 为连续旋转角，并将头部相对身体偏转 yRot 归零，确保头与身体 100% 同步丝滑旋转
        state.bodyRot = syncedYaw;
        state.yRot = 0.0F;
        state.xRot = 0.0F;

        event.getPoseStack().pushPose();
        event.getPoseStack().translate(0.0D, HOVER_OFFSET_Y, 0.0D);
        PUSHED_ENTITIES.push(state.id);
    }

    public static void onRenderPlayerPost(RenderPlayerEvent.Post<?> event) {
        AvatarRenderState state = event.getRenderState();
        if (!PUSHED_ENTITIES.isEmpty() && PUSHED_ENTITIES.peek() == state.id) {
            PUSHED_ENTITIES.pop();
            event.getPoseStack().popPose();
        }
    }
}
