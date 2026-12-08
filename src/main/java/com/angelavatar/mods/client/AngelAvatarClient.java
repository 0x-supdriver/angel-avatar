package com.angelavatar.mods.client;

import net.minecraft.client.Minecraft;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.neoforge.client.event.RegisterMenuScreensEvent;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;
import net.neoforged.neoforge.client.network.ClientPacketDistributor;

import com.angelavatar.mods.menu.AvatarMenus;
import com.angelavatar.mods.network.AngelNetwork;

/**
 * 客户端专属注册入口（仅在 {@code Dist.CLIENT} 触发，绝不在专用服务端加载）。
 */
public final class AngelAvatarClient {

    private AngelAvatarClient() {
    }

    public static void init(IEventBus modEventBus, ModContainer modContainer) {
        modEventBus.addListener(AngelAvatarClient::onRegisterMenuScreens);

        // 接入 NeoForge 原生 Mods -> AngelAvatar -> Config 入口
        modContainer.registerExtensionPoint(IConfigScreenFactory.class, (container, parent) -> {
            Minecraft mc = Minecraft.getInstance();
            if (mc.player != null && mc.getConnection() != null) {
                // 游戏内直接请求服务端最新配置（服务端严格校验 OP2 后回推快照打开完整配置屏）
                ClientPacketDistributor.sendToServer(new AngelNetwork.RequestConfigPayload(0, ""));
                return parent;
            }
            return AngelConfigScreen.offline(parent);
        });

        // 绑定 S2C 配置快照回调：打开或热刷新 AngelConfigScreen
        AngelNetwork.setClientSnapshotHandler(payload -> {
            Minecraft mc = Minecraft.getInstance();
            if (mc.screen instanceof AngelConfigScreen existing) {
                existing.applySnapshot(payload);
            } else {
                mc.setScreen(AngelConfigScreen.fromSnapshot(mc.screen, payload));
            }
        });

        // 绑定 S2C 假人头顶体像素聊天气泡同步与渲染事件
        AngelNetwork.setClientChatBubbleHandler(ChatBubbleRenderer::onBubblePacket);
        net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener(ChatBubbleRenderer::onRenderNameTag);

        // 绑定 S2C 杀戮光环视觉同步（头身同步连续旋转 + 0.2 格纯视觉悬浮）
        AngelNetwork.setClientKillAuraVisualHandler(KillAuraVisualRenderer::onVisualPacket);
        net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener(KillAuraVisualRenderer::onRenderPlayerPre);
        net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener(KillAuraVisualRenderer::onRenderPlayerPost);

        // 绑定 S2C 假人背包任务队列快照回调
        AngelNetwork.setClientTaskQueueHandler(payload -> {
            Minecraft mc = Minecraft.getInstance();
            if (mc.screen instanceof AvatarInventoryScreen invScreen
                    && invScreen.getMenu().containerId == payload.containerId()) {
                invScreen.applyTaskQueueSnapshot(payload);
            }
        });
    }

    private static void onRegisterMenuScreens(RegisterMenuScreensEvent event) {
        event.register(AvatarMenus.AVATAR_INVENTORY.get(), AvatarInventoryScreen::new);
    }
}
