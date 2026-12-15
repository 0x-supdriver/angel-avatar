package com.angelavatar.mods.config;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import org.slf4j.Logger;
import org.yaml.snakeyaml.Yaml;

import com.angelavatar.mods.AngelAvatarMod;

/**
 * 各项硬限制（{@code config/angelavatar/limits.yml}）。
 *
 * <p>单独成文件、不进 GUI：这些是服主按服调参用的运维项，不适合在游戏里误点。
 * 也不放进 common.yml / behavior.yml，避免被 GUI 保存时覆盖掉。
 *
 * <p>单位约定：距离=格，时长=tick（20 tick = 1 秒）。
 */
public record LimitConfig(
        double moveMaxDistanceBlocks,
        double wanderMaxCenterDistanceBlocks,
        double followMaxDistanceBlocks,
        double lookAtMaxDistanceBlocks,
        double dropItemMaxDistanceBlocks,
        int maxMovementTaskTicks,
        int sayRateLimitWindowTicks,
        int sayRateLimitMaxMessages,
        int lookAtTrackMaxTicks,
        int queryBlocksCooldownTicks,
        int chatroomMinSeconds,
        int chatroomMaxSeconds,
        int chatroomCooldownSeconds,
        int chatroomMaxMessages
) {
    private static final Logger LOGGER = AngelAvatarMod.LOGGER;

    public static final LimitConfig DEFAULTS = new LimitConfig(
            256.0D, 256.0D, 64.0D, 32.0D, 4.5D,
            6000, 100, 0, 600, 20, 30, 300, 120, 30
    );

    // 注意：只能用字面量做回落，不能引用 DEFAULTS —— 静态初始化顺序会导致 DEFAULTS 此时还是 null
    public LimitConfig {
        moveMaxDistanceBlocks = clampDistance(moveMaxDistanceBlocks, 256.0D);
        wanderMaxCenterDistanceBlocks = clampDistance(wanderMaxCenterDistanceBlocks, 256.0D);
        followMaxDistanceBlocks = clampDistance(followMaxDistanceBlocks, 64.0D);
        lookAtMaxDistanceBlocks = clampDistance(lookAtMaxDistanceBlocks, 32.0D);
        dropItemMaxDistanceBlocks = clampDistance(dropItemMaxDistanceBlocks, 4.5D);
        maxMovementTaskTicks = clampTicks(maxMovementTaskTicks, 6000);
        sayRateLimitWindowTicks = Math.max(1, clampTicks(sayRateLimitWindowTicks, 100));
        // 0 = 关闭限速
        sayRateLimitMaxMessages = Math.max(0, sayRateLimitMaxMessages);
        lookAtTrackMaxTicks = clampTicks(lookAtTrackMaxTicks, 600);
        chatroomMinSeconds = Math.max(1, chatroomMinSeconds);
        chatroomMaxSeconds = Math.max(chatroomMinSeconds, chatroomMaxSeconds);
        chatroomCooldownSeconds = Math.max(1, chatroomCooldownSeconds);
        chatroomMaxMessages = Math.max(1, chatroomMaxMessages);
        // 0 = 无冷却
        queryBlocksCooldownTicks = Math.max(0, queryBlocksCooldownTicks);
    }

    private static double clampDistance(double value, double fallback) {
        if (!Double.isFinite(value) || value <= 0.0D) {
            return fallback;
        }
        return Math.min(4096.0D, value);
    }

    private static int clampTicks(int value, int fallback) {
        if (value <= 0) {
            return fallback;
        }
        return Math.min(7_200_000, value);
    }

    public static LimitConfig loadOrCreate(Path file) {
        if (!Files.isRegularFile(file)) {
            writeDefaultYaml(file);
            return DEFAULTS;
        }
        try (InputStream in = Files.newInputStream(file)) {
            Object loaded = new Yaml().load(in);
            if (!(loaded instanceof Map<?, ?> raw)) {
                LOGGER.warn("限制配置 {} 格式非法，使用默认值。", file);
                return DEFAULTS;
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> root = (Map<String, Object>) raw;
            return fromMap(root);
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("读取限制配置 {} 失败（{}），使用默认值。", file, e.toString());
            return DEFAULTS;
        }
    }

    public static LimitConfig fromMap(Map<String, Object> root) {
        LimitConfig d = DEFAULTS;
        return new LimitConfig(
                asDouble(root.get("move_max_distance_blocks"), d.moveMaxDistanceBlocks),
                asDouble(root.get("wander_max_center_distance_blocks"), d.wanderMaxCenterDistanceBlocks),
                asDouble(root.get("follow_max_distance_blocks"), d.followMaxDistanceBlocks),
                asDouble(root.get("look_at_max_distance_blocks"), d.lookAtMaxDistanceBlocks),
                asDouble(root.get("drop_item_max_distance_blocks"), d.dropItemMaxDistanceBlocks),
                asInt(root.get("max_movement_task_ticks"), d.maxMovementTaskTicks),
                asInt(root.get("say_rate_limit_window_ticks"), d.sayRateLimitWindowTicks),
                asInt(root.get("say_rate_limit_max_messages"), d.sayRateLimitMaxMessages),
                asInt(root.get("look_at_track_max_ticks"), d.lookAtTrackMaxTicks),
                asInt(root.get("query_blocks_cooldown_ticks"), d.queryBlocksCooldownTicks),
                asInt(root.get("chatroom_min_seconds"), d.chatroomMinSeconds),
                asInt(root.get("chatroom_max_seconds"), d.chatroomMaxSeconds),
                asInt(root.get("chatroom_cooldown_seconds"), d.chatroomCooldownSeconds),
                asInt(root.get("chatroom_max_messages"), d.chatroomMaxMessages)
        );
    }

    private static void writeDefaultYaml(Path file) {
        String yaml = """
                # AngelAvatar 限制项（运维配置，不进游戏内 GUI）
                # 单位：距离=格；时长=tick（20 tick = 1 秒）；0 表示不限制（仅 say 限速与 query_blocks 冷却支持 0）
                # 改完执行 /angela config reload 生效。

                # move / sneak_move 单次目标的最远水平距离（格）
                move_max_distance_blocks: 256
                # wander 自定义 center_x/center_z 离假人的最远距离（格）
                wander_max_center_distance_blocks: 256
                # follow 目标解析距离（格）
                follow_max_distance_blocks: 64
                # look_at 目标解析距离（格）
                look_at_max_distance_blocks: 32
                # drop_item 朝向目标的最大距离（格，默认=原版交互距离）
                drop_item_max_distance_blocks: 4.5
                # 移动类任务（follow/wander）单任务最长时长（tick）
                max_movement_task_ticks: 6000
                # say 限速：窗口（tick）+ 窗口内最多调用次数；max=0 表示关闭限速
                say_rate_limit_window_ticks: 100
                say_rate_limit_max_messages: 0
                # 临时聊天室按实际秒计时，创建时锁定规则。每条完整发言计一次，退出或解散后个人冷却。
                chatroom_min_seconds: 30
                chatroom_max_seconds: 300
                chatroom_cooldown_seconds: 120
                chatroom_max_messages: 30
                # look_at track=true 的最长持续时长（tick）
                look_at_track_max_ticks: 600
                # query_blocks 每个假人的冷却（tick）；0 表示无冷却
                query_blocks_cooldown_ticks: 20
                """;
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, yaml, StandardCharsets.UTF_8);
            LOGGER.info("已生成默认限制配置：{}", file);
        } catch (IOException e) {
            LOGGER.warn("生成默认限制配置 {} 失败：{}", file, e.toString());
        }
    }

    private static double asDouble(Object value, double fallback) {
        if (value instanceof Number n) {
            return n.doubleValue();
        }
        if (value instanceof String s) {
            try {
                return Double.parseDouble(s.trim());
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        return fallback;
    }

    private static int asInt(Object value, int fallback) {
        if (value instanceof Number n) {
            return n.intValue();
        }
        if (value instanceof String s) {
            try {
                return Integer.parseInt(s.trim());
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        return fallback;
    }
}
