package com.angelavatar.mods.client;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.RenderNameTagEvent;

import com.angelavatar.mods.network.AngelNetwork;

/**
 * 假人头顶 3D 体像素聊天气泡客户端渲染器。
 * <p>
 * 视觉风格：白底黑字、黑色像素圆角轮廓 + 底部小尖角、厚度严格为 1 原版方块像素（{@code 1/16 = 0.0625} 格）。
 */
public final class ChatBubbleRenderer {

    /** 厚度：1 个原版方块像素（1/16 格）。 */
    private static final float VOXEL_THICKNESS = 1.0F / 16.0F;
    /** 黑色像素轮廓边框宽度（半个方块像素，与字体缩放协调）。 */
    private static final float BORDER_PX = 1.0F / 32.0F;
    /** 文字渲染缩放（略小于名牌 0.025，保证多行紧凑清晰）。 */
    private static final float TEXT_SCALE = 0.018F;
    /** 单行最大像素宽与最大行数。 */
    private static final int MAX_LINE_WIDTH_PX = 124;
    private static final int MAX_LINES = 4;
    /** 最大可见距离平方（32 格）。 */
    private static final double MAX_RENDER_DIST_SQ = 32.0D * 32.0D;

    private static final long FADE_IN_MS = 150L;
    private static final long FADE_OUT_MS = 450L;

    private record BubbleEntry(String text, long createdAtMs, long durationMs) {
    }

    private static final Map<Integer, BubbleEntry> ACTIVE_BUBBLES = new ConcurrentHashMap<>();

    private ChatBubbleRenderer() {
    }

    public static void onBubblePacket(AngelNetwork.ChatBubblePayload payload) {
        if (payload == null || payload.text() == null || payload.text().isBlank()) {
            return;
        }
        long durationMs = Math.max(2000L, payload.durationTicks() * 50L);
        ACTIVE_BUBBLES.put(payload.entityId(), new BubbleEntry(payload.text(), System.currentTimeMillis(), durationMs));
    }

    public static void clearAll() {
        ACTIVE_BUBBLES.clear();
    }

    public static void onRenderNameTag(RenderNameTagEvent.DoRender event) {
        if (!(event.getEntityRenderState() instanceof AvatarRenderState avatarState)) {
            return;
        }
        // 仅在渲染主名牌时附带绘制一次，避免计分板副名牌重复绘制
        if (avatarState.nameTag == null || event.getContent() != avatarState.nameTag) {
            return;
        }
        if (avatarState.nameTagAttachment == null || avatarState.distanceToCameraSq > MAX_RENDER_DIST_SQ) {
            return;
        }
        BubbleEntry entry = ACTIVE_BUBBLES.get(avatarState.id);
        if (entry == null) {
            return;
        }
        long elapsed = System.currentTimeMillis() - entry.createdAtMs();
        if (elapsed >= entry.durationMs()) {
            ACTIVE_BUBBLES.remove(avatarState.id, entry);
            return;
        }

        float alpha = 1.0F;
        if (elapsed < FADE_IN_MS) {
            alpha = Math.max(0.05F, (float) elapsed / (float) FADE_IN_MS);
        } else if (elapsed > entry.durationMs() - FADE_OUT_MS) {
            alpha = Math.max(0.0F, (float) (entry.durationMs() - elapsed) / (float) FADE_OUT_MS);
        }
        if (alpha <= 0.02F) {
            return;
        }

        Minecraft mc = Minecraft.getInstance();
        Font font = mc.font;
        List<FormattedCharSequence> rawLines = font.split(Component.literal(entry.text()), MAX_LINE_WIDTH_PX);
        if (rawLines.isEmpty()) {
            return;
        }
        List<FormattedCharSequence> lines = rawLines.size() > MAX_LINES
                ? new ArrayList<>(rawLines.subList(0, MAX_LINES))
                : rawLines;

        int maxLinePx = 0;
        for (FormattedCharSequence line : lines) {
            maxLinePx = Math.max(maxLinePx, font.width(line));
        }

        float padX = 0.055F;
        float padY = 0.042F;
        float lineHeightWorld = 10.0F * TEXT_SCALE;
        float innerW = Math.max(0.28F, maxLinePx * TEXT_SCALE + padX * 2.0F);
        float innerH = lines.size() * lineHeightWorld + padY * 2.0F;
        float halfW = innerW * 0.5F;
        float halfT = VOXEL_THICKNESS * 0.5F;
        float b = BORDER_PX;
        float tailHalf = b;
        float bottomY = 0.0F;
        float topY = innerH;

        PoseStack poseStack = event.getPoseStack();
        Vec3 att = avatarState.nameTagAttachment;
        int fullBright = LightCoordsUtil.FULL_BRIGHT;
        int alphaByte = Math.max(4, Math.min(255, Math.round(alpha * 255.0F)));

        poseStack.pushPose();
        // 悬浮在名牌上方，并面向观察者相机
        poseStack.translate(att.x, att.y + 0.86D, att.z);
        poseStack.mulPose(event.getCameraRenderState().orientation);

        // 1. 绘制 3D 体像素白底与黑色像素轮廓（厚度 1/16 方块）
        event.getSubmitNodeCollector().submitCustomGeometry(
                poseStack,
                RenderTypes.textBackground(),
                (pose, buf) -> {
                    // 白色主体填充块
                    emitVoxelBox(pose, buf, -halfW, bottomY, -halfT, halfW, topY, halfT,
                            248, 248, 248, alphaByte, fullBright);

                    // 黑色像素轮廓（四角留空形成像素圆角）
                    int br = 22, bg = 22, bb = 22;
                    // 上边
                    emitVoxelBox(pose, buf, -halfW, topY, -halfT, halfW, topY + b, halfT,
                            br, bg, bb, alphaByte, fullBright);
                    // 左边
                    emitVoxelBox(pose, buf, -halfW - b, bottomY, -halfT, -halfW, topY, halfT,
                            br, bg, bb, alphaByte, fullBright);
                    // 右边
                    emitVoxelBox(pose, buf, halfW, bottomY, -halfT, halfW + b, topY, halfT,
                            br, bg, bb, alphaByte, fullBright);
                    // 下边（中间为小尖角留出开口）
                    emitVoxelBox(pose, buf, -halfW, bottomY - b, -halfT, -tailHalf, bottomY, halfT,
                            br, bg, bb, alphaByte, fullBright);
                    emitVoxelBox(pose, buf, tailHalf, bottomY - b, -halfT, halfW, bottomY, halfT,
                            br, bg, bb, alphaByte, fullBright);

                    // 底部居中像素小尖角（白芯 + 底部居中黑像素尖端）
                    emitVoxelBox(pose, buf, -tailHalf, bottomY - b, -halfT, tailHalf, bottomY, halfT,
                            248, 248, 248, alphaByte, fullBright);
                    emitVoxelBox(pose, buf, -tailHalf, bottomY - 2.0F * b, -halfT, tailHalf, bottomY - b, halfT,
                            br, bg, bb, alphaByte, fullBright);
                }
        );

        // 2. 在正面（+Z）绘制清晰黑字（微微前移 0.002 格避免 Z-fighting）
        poseStack.pushPose();
        poseStack.translate(0.0F, topY - padY, halfT + 0.002F);
        poseStack.scale(TEXT_SCALE, -TEXT_SCALE, TEXT_SCALE);
        int textColor = (alphaByte << 24) | 0x181818;
        for (int i = 0; i < lines.size(); i++) {
            FormattedCharSequence line = lines.get(i);
            float lineX = -font.width(line) * 0.5F;
            float lineY = i * 10.0F;
            event.getSubmitNodeCollector().submitText(
                    poseStack,
                    lineX,
                    lineY,
                    line,
                    false,
                    Font.DisplayMode.NORMAL,
                    fullBright,
                    textColor,
                    0,
                    0
            );
        }
        poseStack.popPose();
        poseStack.popPose();
    }

    /** 绘制一个带轻微六面明暗区分的 3D 体像素长方体。 */
    private static void emitVoxelBox(
            PoseStack.Pose pose,
            VertexConsumer buf,
            float x0, float y0, float z0,
            float x1, float y1, float z1,
            int r, int g, int b, int a,
            int light
    ) {
        // 正面 (+Z)
        emitQuad(pose, buf, x0, y0, z1, x1, y0, z1, x1, y1, z1, x0, y1, z1, r, g, b, a, light);
        // 背面 (-Z)
        int br = (int) (r * 0.88F), bg = (int) (g * 0.88F), bb = (int) (b * 0.88F);
        emitQuad(pose, buf, x1, y0, z0, x0, y0, z0, x0, y1, z0, x1, y1, z0, br, bg, bb, a, light);
        // 顶面 (+Y)
        int tr = (int) (r * 0.95F), tg = (int) (g * 0.95F), tb = (int) (b * 0.95F);
        emitQuad(pose, buf, x0, y1, z1, x1, y1, z1, x1, y1, z0, x0, y1, z0, tr, tg, tb, a, light);
        // 底面 (-Y)
        int dr = (int) (r * 0.72F), dg = (int) (g * 0.72F), db = (int) (b * 0.72F);
        emitQuad(pose, buf, x0, y0, z0, x1, y0, z0, x1, y0, z1, x0, y0, z1, dr, dg, db, a, light);
        // 左侧面 (-X)
        int sr = (int) (r * 0.82F), sg = (int) (g * 0.82F), sb = (int) (b * 0.82F);
        emitQuad(pose, buf, x0, y0, z0, x0, y0, z1, x0, y1, z1, x0, y1, z0, sr, sg, sb, a, light);
        // 右侧面 (+X)
        emitQuad(pose, buf, x1, y0, z1, x1, y0, z0, x1, y1, z0, x1, y1, z1, sr, sg, sb, a, light);
    }

    private static void emitQuad(
            PoseStack.Pose pose,
            VertexConsumer buf,
            float x0, float y0, float z0,
            float x1, float y1, float z1,
            float x2, float y2, float z2,
            float x3, float y3, float z3,
            int r, int g, int b, int a,
            int light
    ) {
        buf.addVertex(pose, x0, y0, z0).setColor(r, g, b, a).setLight(light);
        buf.addVertex(pose, x1, y1, z1).setColor(r, g, b, a).setLight(light);
        buf.addVertex(pose, x2, y2, z2).setColor(r, g, b, a).setLight(light);
        buf.addVertex(pose, x3, y3, z3).setColor(r, g, b, a).setLight(light);
    }
}
