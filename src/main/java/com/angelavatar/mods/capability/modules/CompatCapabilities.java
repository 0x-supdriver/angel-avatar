package com.angelavatar.mods.capability.modules;

import java.util.List;
import java.util.Map;

import net.neoforged.fml.ModList;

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
 * 0x8 第三方模组兼容子模块：自动适配 CurseForge {@code tpa_anywhere} 与 Modrinth {@code warputils}。
 *
 * <p>未安装对应模组时，相关能力默认禁用（{@code defaultEnabled=false}），不污染 LLM 工具集。
 */
public final class CompatCapabilities {

    public static final String MOD_TPA_ANYWHERE = "tpa_anywhere";
    public static final String MOD_WARPUTILS = "warputils";

    public static final int TPA_REQUEST = CapabilityId.encode(CapabilityId.MODULE_COMPAT, 0x00);
    public static final int TPA_RESPOND = CapabilityId.encode(CapabilityId.MODULE_COMPAT, 0x01);
    public static final int WARP_TELEPORT = CapabilityId.encode(CapabilityId.MODULE_COMPAT, 0x02);

    private CompatCapabilities() {
    }

    public static void registerAll(CapabilityRegistry registry) {
        boolean hasTpaMod = isModLoaded(MOD_TPA_ANYWHERE) || isModLoaded(MOD_WARPUTILS);
        boolean hasWarpUtils = isModLoaded(MOD_WARPUTILS);

        registry.register(new Capability(
                TPA_REQUEST,
                "tpa_request",
                "向目标玩家发起传送请求（适配 TPA Anywhere 与 WarpUtils 的 /tpa、/tpahere）",
                CapabilityChannel.NONE,
                false,
                hasTpaMod,
                20,
                List.of(
                        ParamSchema.required("target", ParamSchema.ParamType.STRING, "len:1..32"),
                        ParamSchema.optional("mode", ParamSchema.ParamType.ENUM, "tpa", "tpa|tpahere")
                ),
                CompatCapabilities::handleTpaRequest
        ));

        registry.register(new Capability(
                TPA_RESPOND,
                "tpa_respond",
                "接受或拒绝收到的玩家传送请求（自动适配 TPA Anywhere 与 WarpUtils 指令）",
                CapabilityChannel.NONE,
                false,
                hasTpaMod,
                10,
                List.of(
                        ParamSchema.required("accept", ParamSchema.ParamType.BOOL),
                        ParamSchema.optional("target", ParamSchema.ParamType.STRING, "", "len:0..32")
                ),
                CompatCapabilities::handleTpaRespond
        ));

        registry.register(new Capability(
                WARP_TELEPORT,
                "warp_teleport",
                "WarpUtils 传送能力：传送到家(home)、公共传送点(warp)、出生点(spawn)或返回(back)",
                CapabilityChannel.NONE,
                false,
                hasWarpUtils,
                40,
                List.of(
                        ParamSchema.required("mode", ParamSchema.ParamType.ENUM, "home|warp|spawn|back"),
                        ParamSchema.optional("name", ParamSchema.ParamType.STRING, "", "len:0..32")
                ),
                CompatCapabilities::handleWarpTeleport
        ));
    }

    private static CapabilityResult handleTpaRequest(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
        AngelFakePlayer player = ctx.fakePlayer();
        if (player == null || player.level().getServer() == null) {
            return CapabilityResult.failed("假人未上线或服务端不可用。");
        }
        if (!isModLoaded(MOD_TPA_ANYWHERE) && !isModLoaded(MOD_WARPUTILS)) {
            return CapabilityResult.failed("未检测到 tpa_anywhere 或 warputils 模组。");
        }
        String target = String.valueOf(args.get("target")).trim();
        String mode = String.valueOf(args.getOrDefault("mode", "tpa")).trim().toLowerCase();
        String cmd = ("tpahere".equals(mode) ? "tpahere " : "tpa ") + target;
        player.level().getServer().getCommands().performPrefixedCommand(player.createCommandSourceStack(), cmd);
        return CapabilityResult.success("已发送传送请求：/" + cmd);
    }

    private static CapabilityResult handleTpaRespond(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
        AngelFakePlayer player = ctx.fakePlayer();
        if (player == null || player.level().getServer() == null) {
            return CapabilityResult.failed("假人未上线或服务端不可用。");
        }
        boolean hasTpaAnywhere = isModLoaded(MOD_TPA_ANYWHERE);
        boolean hasWarpUtils = isModLoaded(MOD_WARPUTILS);
        if (!hasTpaAnywhere && !hasWarpUtils) {
            return CapabilityResult.failed("未检测到 tpa_anywhere 或 warputils 模组。");
        }
        boolean accept = Boolean.TRUE.equals(args.get("accept"));
        String target = args.get("target") != null ? String.valueOf(args.get("target")).trim() : "";

        String cmd;
        if (hasTpaAnywhere) {
            cmd = (accept ? "tpaccept" : "tpdeny") + (target.isEmpty() ? "" : " " + target);
        } else {
            cmd = (accept ? "tpaaccept" : "tpadeny") + (target.isEmpty() ? "" : " " + target);
        }
        player.level().getServer().getCommands().performPrefixedCommand(player.createCommandSourceStack(), cmd);
        return CapabilityResult.success("已响应传送请求：/" + cmd);
    }

    private static CapabilityResult handleWarpTeleport(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
        AngelFakePlayer player = ctx.fakePlayer();
        if (player == null || player.level().getServer() == null) {
            return CapabilityResult.failed("假人未上线或服务端不可用。");
        }
        if (!isModLoaded(MOD_WARPUTILS)) {
            return CapabilityResult.failed("未检测到 warputils 模组。");
        }
        String mode = String.valueOf(args.get("mode")).trim().toLowerCase();
        String name = args.get("name") != null ? String.valueOf(args.get("name")).trim() : "";
        String cmd = switch (mode) {
            case "home" -> name.isEmpty() ? "home" : "home " + name;
            case "warp" -> name.isEmpty() ? "warps" : "warp " + name;
            case "spawn" -> "spawn";
            case "back" -> "back";
            default -> "";
        };
        if (cmd.isEmpty()) {
            return CapabilityResult.failed("不支持的传送模式：" + mode);
        }
        player.level().getServer().getCommands().performPrefixedCommand(player.createCommandSourceStack(), cmd);
        return CapabilityResult.success("已执行传送指令：/" + cmd);
    }

    private static boolean isModLoaded(String modId) {
        try {
            return ModList.get() != null && ModList.get().isLoaded(modId);
        } catch (Throwable ignored) {
            // 离线单元测试环境未初始化 FML ModList
            return false;
        }
    }
}
