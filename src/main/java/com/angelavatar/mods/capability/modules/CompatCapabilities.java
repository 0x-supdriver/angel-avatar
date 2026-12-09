package com.angelavatar.mods.capability.modules;

import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import net.minecraft.server.MinecraftServer;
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
 * 即使安装，也需服主显式启用：这些能力会拼装第三方指令，历史实现存在参数注入面（N1/P02）。
 */
public final class CompatCapabilities {

    public static final String MOD_TPA_ANYWHERE = "tpa_anywhere";
    public static final String MOD_WARPUTILS = "warputils";

    public static final int TPA_REQUEST = CapabilityId.encode(CapabilityId.MODULE_COMPAT, 0x00);
    public static final int TPA_RESPOND = CapabilityId.encode(CapabilityId.MODULE_COMPAT, 0x01);
    public static final int WARP_TELEPORT = CapabilityId.encode(CapabilityId.MODULE_COMPAT, 0x02);

    /** 合法玩家名（与 MC 用户名一致）。 */
    private static final Pattern PLAYER_NAME = Pattern.compile("^[A-Za-z0-9_]{1,16}$");
    /** 合法家名 / warp 名。 */
    private static final Pattern HOME_WARP_NAME = Pattern.compile("^[A-Za-z0-9_-]{1,32}$");

    private CompatCapabilities() {
    }

    public static void registerAll(CapabilityRegistry registry) {
        // 拍板口径：装了对应模组就默认启用；common.yml 的 compat_teleport_enabled 可一键关闭（GUI 也有开关）
        boolean defaultEnabled = isModLoaded(MOD_TPA_ANYWHERE) || isModLoaded(MOD_WARPUTILS);

        registry.register(new Capability(
                TPA_REQUEST,
                "tpa_request",
                "向目标玩家发起传送请求（适配 TPA Anywhere 与 WarpUtils 的 /tpa、/tpahere）",
                CapabilityChannel.NONE,
                false,
                defaultEnabled,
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
                defaultEnabled,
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
                "WarpUtils 传送能力：传送到家(home)、设家(sethome)、公共传送点(warp)、出生点(spawn)或返回(back)",
                CapabilityChannel.NONE,
                false,
                defaultEnabled,
                40,
                List.of(
                        ParamSchema.required("mode", ParamSchema.ParamType.ENUM, "home|sethome|warp|spawn|back"),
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
        if (!com.angelavatar.mods.config.AvatarConfig.settings.compatTeleportEnabled()) {
            return CapabilityResult.failed("已禁用第三方传送兼容（common.yml: compat_teleport_enabled=false）。");
        }
        // 先做参数强校验（注入串在这里就被挡下），再判模组是否可用，避免"没装模组"掩盖校验缺口
        MinecraftServer server = player.level().getServer();
        String rawTarget = args.get("target") == null ? "" : String.valueOf(args.get("target")).trim();
        String target = resolveOnlinePlayerName(server, rawTarget);
        if (target == null || !PLAYER_NAME.matcher(target).matches()) {
            return CapabilityResult.failed("目标玩家不存在或不在线，或名称非法：" + rawTarget);
        }
        if (!isModLoaded(MOD_TPA_ANYWHERE) && !isModLoaded(MOD_WARPUTILS)) {
            return CapabilityResult.failed("未检测到 tpa_anywhere 或 warputils 模组。");
        }
        String mode = String.valueOf(args.getOrDefault("mode", "tpa")).trim().toLowerCase();
        String cmd = ("tpahere".equals(mode) ? "tpahere " : "tpa ") + target;
        return runCommand(player, cmd);
    }

    private static CapabilityResult handleTpaRespond(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
        AngelFakePlayer player = ctx.fakePlayer();
        if (player == null || player.level().getServer() == null) {
            return CapabilityResult.failed("假人未上线或服务端不可用。");
        }
        if (!com.angelavatar.mods.config.AvatarConfig.settings.compatTeleportEnabled()) {
            return CapabilityResult.failed("已禁用第三方传送兼容（common.yml: compat_teleport_enabled=false）。");
        }
        boolean accept = Boolean.TRUE.equals(args.get("accept"));
        String rawTarget = args.get("target") == null ? "" : String.valueOf(args.get("target")).trim();
        String target = "";
        if (!rawTarget.isEmpty()) {
            target = resolveOnlinePlayerName(player.level().getServer(), rawTarget);
            if (target == null || !PLAYER_NAME.matcher(target).matches()) {
                return CapabilityResult.failed("目标玩家不存在或不在线，或名称非法：" + rawTarget);
            }
        }
        boolean hasTpaAnywhere = isModLoaded(MOD_TPA_ANYWHERE);
        boolean hasWarpUtils = isModLoaded(MOD_WARPUTILS);
        if (!hasTpaAnywhere && !hasWarpUtils) {
            return CapabilityResult.failed("未检测到 tpa_anywhere 或 warputils 模组。");
        }

        String cmd;
        if (hasTpaAnywhere) {
            cmd = (accept ? "tpaccept" : "tpdeny") + (target.isEmpty() ? "" : " " + target);
        } else {
            cmd = (accept ? "tpaaccept" : "tpadeny") + (target.isEmpty() ? "" : " " + target);
        }
        return runCommand(player, cmd);
    }

    private static CapabilityResult handleWarpTeleport(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
        AngelFakePlayer player = ctx.fakePlayer();
        if (player == null || player.level().getServer() == null) {
            return CapabilityResult.failed("假人未上线或服务端不可用。");
        }
        if (!com.angelavatar.mods.config.AvatarConfig.settings.compatTeleportEnabled()) {
            return CapabilityResult.failed("已禁用第三方传送兼容（common.yml: compat_teleport_enabled=false）。");
        }
        String mode = String.valueOf(args.get("mode")).trim().toLowerCase();
        String name = args.get("name") == null ? "" : String.valueOf(args.get("name")).trim();
        if (!name.isEmpty() && !HOME_WARP_NAME.matcher(name).matches()) {
            return CapabilityResult.failed("家/warp 名称非法（仅允许字母、数字、下划线、短横线，1..32 字符）：" + name);
        }
        if (!isModLoaded(MOD_WARPUTILS)) {
            return CapabilityResult.failed("未检测到 warputils 模组。");
        }
        String cmd = switch (mode) {
            case "home" -> name.isEmpty() ? "home" : "home " + name;
            case "sethome" -> name.isEmpty() ? "sethome" : "sethome " + name;
            case "warp" -> name.isEmpty() ? "warps" : "warp " + name;
            case "spawn" -> "warp spawn";
            case "back" -> "back";
            default -> "";
        };
        if (cmd.isEmpty()) {
            return CapabilityResult.failed("不支持的传送模式：" + mode);
        }
        // `/warps` 只是列出传送点，返回值可能为 0，不能按失败处理
        boolean listing = "warp".equals(mode) && name.isEmpty();
        return runCommand(player, cmd, listing);
    }

    /**
     * 以假人身份执行一条已强校验的外部指令，并按 Brigadier 返回值判定成败（N14/P02）。
     */
    private static CapabilityResult runCommand(AngelFakePlayer player, String cmd) {
        return runCommand(player, cmd, false);
    }

    private static CapabilityResult runCommand(AngelFakePlayer player, String cmd, boolean allowZeroResult) {
        int result;
        try {
            // 直接走 Brigadier dispatcher 以取得返回值（performPrefixedCommand 为 void，无法判成败）
            result = player.level().getServer().getCommands().getDispatcher()
                    .execute(cmd, player.createCommandSourceStack());
        } catch (Exception e) {
            return CapabilityResult.failed("执行 /" + cmd + " 失败：" + e);
        }
        if (!allowZeroResult && result <= 0) {
            return CapabilityResult.failed("执行 /" + cmd + " 未被服务端接受（返回值 " + result
                    + "：目标不存在、无权限或模组指令不匹配）。");
        }
        return CapabilityResult.success("已执行指令：/" + cmd + "。");
    }

    /**
     * 把 LLM 传入的目标名解析为在线玩家的真实 {@code GameProfile.name()}。
     *
     * @return 规范化的在线玩家名；找不到（或重名歧义）时返回 {@code null}
     */
    private static String resolveOnlinePlayerName(MinecraftServer server, String raw) {
        if (server == null || raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        for (var p : server.getPlayerList().getPlayers()) {
            if (p.getGameProfile().name().equalsIgnoreCase(trimmed)) {
                return p.getGameProfile().name();
            }
        }
        for (var p : server.getPlayerList().getPlayers()) {
            if (p.getDisplayName().getString().equalsIgnoreCase(trimmed)) {
                return p.getGameProfile().name();
            }
        }
        return null;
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
