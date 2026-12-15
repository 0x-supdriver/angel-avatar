package com.angelavatar.mods.entity;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;

import com.mojang.authlib.GameProfile;
import com.mojang.logging.LogUtils;

import net.minecraft.core.UUIDUtil;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec3;

import com.angelavatar.mods.config.AvatarConfig;
import com.angelavatar.mods.config.ModelEntry;

/** 按配置在主世界出生点生成假玩家，并按需拉取 2D 皮肤。 */
public final class FakeAvatarSpawner {

    private static final Logger LOGGER = LogUtils.getLogger();

    /** 2D 皮肤账号解析超时；超时按内置占位皮肤处理，不阻断假人生成。 */
    private static final long SKIN_FETCH_TIMEOUT_SECONDS = 10L;

    /** P08：死亡重建熔断窗口（同一 player_id 10 秒内重建超过 3 次即判定死循环）。 */
    private static final long RESPAWN_WINDOW_MS = 10_000L;
    private static final int MAX_RESPAWNS_PER_WINDOW = 3;
    private static final Map<String, Deque<Long>> RESPAWN_TIMESTAMPS = new ConcurrentHashMap<>();

    /** 复用单个 HttpClient 实例请求 Mojang 公开皮肤接口，避免每次拉取皮肤都新建线程池。 */
    private static final java.net.http.HttpClient MOJANG_HTTP_CLIENT = java.net.http.HttpClient.newBuilder()
            .connectTimeout(java.time.Duration.ofSeconds(4))
            .build();

    private static final ThreadLocal<Boolean> SUPPRESS_JOIN_BROADCAST = ThreadLocal.withInitial(() -> Boolean.FALSE);

    private FakeAvatarSpawner() {
    }

    public static boolean isSuppressingJoinBroadcast() {
        return Boolean.TRUE.equals(SUPPRESS_JOIN_BROADCAST.get());
    }

    public static void spawn(MinecraftServer server, List<ModelEntry> models, int healthLimit) {
        ServerLevel overworld = server.overworld();
        var homePos = overworld.getRespawnData().pos();
        Vec3 home = new Vec3(homePos.getX() + 0.5D, homePos.getY(), homePos.getZ() + 0.5D);

        for (ModelEntry model : models) {
            spawnSingle(server, model, healthLimit);
        }
    }

    public static boolean spawnSingle(MinecraftServer server, ModelEntry model, int healthLimit) {
        if (AvatarManager.findByPlayerId(model.playerId()).isPresent()) {
            return false;
        }
        ServerLevel overworld = server.overworld();
        var homePos = overworld.getRespawnData().pos();
        Vec3 home = new Vec3(homePos.getX() + 0.5D, homePos.getY(), homePos.getZ() + 0.5D);
        UUID uuid = UUIDUtil.createOfflinePlayerUUID(model.playerId());
        if (model.skinId().isEmpty()) {
            GameProfile profile = createTaggedProfile(uuid, model.playerId());
            server.execute(() -> place(server, overworld, home, model, profile, healthLimit));
        } else {
            CompletableFuture.supplyAsync(() -> resolveSkin(server, model, uuid))
                    .orTimeout(SKIN_FETCH_TIMEOUT_SECONDS, java.util.concurrent.TimeUnit.SECONDS)
                    .handle((profile, error) -> {
                        if (error != null) {
                            LOGGER.warn("拉取账号 {} 的皮肤超时或失败，假人 {} 改用内置占位皮肤。",
                                    model.skinId(), model.displayName());
                            return createTaggedProfile(uuid, model.playerId());
                        }
                        return profile;
                    })
                    .thenAcceptAsync(profile -> place(server, overworld, home, model, profile, healthLimit), server);
        }
        return true;
    }

    public record DespawnResult(boolean despawned, String displayName, boolean poseSaved) {}

    public static boolean despawn(MinecraftServer server, String playerId) {
        return despawnWithResult(server, playerId).despawned();
    }

    public static DespawnResult despawnWithResult(MinecraftServer server, String playerId) {
        var opt = AvatarManager.findByPlayerId(playerId);
        if (opt.isEmpty()) {
            ModelEntry entry = AvatarConfig.findByPlayerId(playerId);
            String fallbackName = (entry != null && !entry.displayName().isBlank()) ? entry.displayName() : playerId;
            return new DespawnResult(false, fallbackName, true);
        }
        AngelFakePlayer player = opt.get();
        String displayName = player.getDisplayName().getString();
        boolean poseSaved = AvatarStateStore.savePose(server, player);
        player.getCapabilitySet().runtime().stopAll(player.getCapabilitySet(), player.createRuntimeContext(), "假人下线");
        com.angelavatar.mods.bridge.BridgeManager.stopOne(playerId);
        AvatarManager.unregister(playerId);
        server.getPlayerList().remove(player);
        server.getPlayerList().broadcastSystemMessage(
                net.minecraft.network.chat.Component.translatable("multiplayer.player.left", player.getDisplayName())
                        .withStyle(net.minecraft.ChatFormatting.YELLOW),
                false
        );
        LOGGER.info("假人 {}（player_id={}）已下线（位置存档保存{}，配置与存档已保留）。",
                displayName, playerId, poseSaved ? "成功" : "失败");
        return new DespawnResult(true, displayName, poseSaved);
    }

    /**
     * 原地静默重建假人实体（保留当前坐标、朝向、血量、饱食度与完整物品栏，不广播进出提示），
     * 用于在切换 Fox/YSM 模型后强制客户端以新 {@code entityId} 立即刷新 3D 模型渲染。
     */
    public static void silentRefreshInPlace(MinecraftServer server, String playerId, String appliedModelId) {
        var opt = AvatarManager.findByPlayerId(playerId);
        var model = com.angelavatar.mods.config.AvatarConfig.findByPlayerId(playerId);
        if (opt.isEmpty() || model == null) {
            return;
        }
        AngelFakePlayer old = opt.get();
        ServerLevel targetLevel = old.level();
        Vec3 pos = old.position();
        float yaw = old.getYRot();
        float pitch = old.getXRot();
        Vec3 home = old.getHome();
        float hp = old.getHealth();
        int food = old.getFoodData().getFoodLevel();
        float sat = old.getFoodData().getSaturationLevel();
        GameProfile profile = old.getGameProfile();

        var oldInv = old.getInventory();
        List<net.minecraft.world.item.ItemStack> savedInv = new java.util.ArrayList<>(oldInv.getContainerSize());
        for (int i = 0; i < oldInv.getContainerSize(); i++) {
            savedInv.add(oldInv.getItem(i).copy());
        }

        old.getCapabilitySet().runtime().stopAll(old.getCapabilitySet(), old.createRuntimeContext(), "假人模型刷新");
        AvatarManager.unregister(playerId);
        server.getPlayerList().remove(old);

        int healthLimit = com.angelavatar.mods.config.AvatarConfig.settings.healthLimit();
        AngelFakePlayer fresh = new AngelFakePlayer(server, targetLevel, profile,
                createFullSkinClientInfo(), model.playerId(), model.displayName());
        fresh.setHome(home);
        loadPersistedPlayerData(server, fresh, profile);
        fresh.copyRespawnPosition(old);

        FakeClientConnection fakeConn = new FakeClientConnection(net.minecraft.network.protocol.PacketFlow.SERVERBOUND);
        fakeConn.bindOwner(fresh);
        SUPPRESS_JOIN_BROADCAST.set(Boolean.TRUE);
        try {
            server.getPlayerList()
                    .placeNewPlayer(fakeConn, fresh, CommonListenerCookie.createInitial(profile, false));
        } finally {
            SUPPRESS_JOIN_BROADCAST.set(Boolean.FALSE);
        }
        if (fresh.connection != null) {
            fresh.connection.markClientLoaded();
        }

        fresh.snapTo(pos.x, pos.y, pos.z, yaw, pitch);
        clearFallState(fresh);
        fresh.setYHeadRot(yaw);
        fresh.setYBodyRot(yaw);
        fresh.setGameMode(GameType.SURVIVAL);
        fresh.setInvulnerable(com.angelavatar.mods.config.AvatarConfig.settings.invulnerable());
        fresh.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.MAX_HEALTH).setBaseValue(healthLimit);
        fresh.setHealth(Math.max(1.0F, Math.min(hp, healthLimit)));
        fresh.getFoodData().setFoodLevel(food);
        fresh.getFoodData().setSaturation(sat);
        var freshInv = fresh.getInventory();
        for (int i = 0; i < Math.min(savedInv.size(), freshInv.getContainerSize()); i++) {
            freshInv.setItem(i, savedInv.get(i));
        }

        // 将目标模型写入新实体并同步（若已加载可选 3D 模型加载器）
        com.angelavatar.mods.compat.model.ModelLoaderBridges.active()
                .syncAfterSilentRefresh(server, fresh, appliedModelId);
        AvatarManager.register(fresh);
    }

    /**
     * 死亡后的真正实体级复活：移除旧死亡实体并生成全新 {@code entityId} 的假人实例，
     * 保证客户端完整收到移除与重生包，彻底避免假人复活后无法被再次攻击的客户端状态脱同步。
     */
    public static void respawnAfterDeath(
            MinecraftServer server,
            AngelFakePlayer deadPlayer,
            Vec3 home,
            List<net.minecraft.world.item.ItemStack> restoredInventory
    ) {
        String playerId = deadPlayer.getPlayerId();
        var model = com.angelavatar.mods.config.AvatarConfig.findByPlayerId(playerId);
        if (model == null) {
            return;
        }
        // P08：熔断——同一假人 10 秒内重建超过 3 次说明"复活即死"死循环，停止重建并转人工
        if (respawnCircuitOpen(playerId)) {
            com.angelavatar.mods.bridge.BridgeManager.stopOne(playerId);
            AvatarManager.unregister(playerId);
            server.getPlayerList().remove(deadPlayer);
            RESPAWN_TIMESTAMPS.remove(playerId);
            LOGGER.error("假人 {}（player_id={}）触发死亡重建熔断：{} 秒内重建超过 {} 次，已停止复活并置为 OFFLINE，请人工排查死亡原因。",
                    model.displayName(), playerId, RESPAWN_WINDOW_MS / 1000L, MAX_RESPAWNS_PER_WINDOW);
            return;
        }
        GameProfile profile = deadPlayer.getGameProfile();
        var modelBridge = com.angelavatar.mods.compat.model.ModelLoaderBridges.active();
        var prevSnapshot = modelBridge.captureBeforeRespawn(deadPlayer);

        // 校验原版个人床/重生锚复活点（若存在且有效则优先按其维度与安全落脚点复活，否则回退 home）
        net.minecraft.server.level.ServerPlayer.RespawnConfig prevRespawn = deadPlayer.getRespawnConfig();
        ServerLevel respawnLevel = server.overworld();
        Vec3 respawnPos = home;
        float respawnYaw = 0.0F;
        float respawnPitch = 0.0F;
        boolean usedPersonalRespawn = false;
        if (prevRespawn != null) {
            var transition = deadPlayer.findRespawnPositionAndUseSpawnBlock(
                    true, net.minecraft.world.level.portal.TeleportTransition.DO_NOTHING);
            if (!transition.missingRespawnBlock() && transition.newLevel() != null) {
                respawnLevel = transition.newLevel();
                respawnPos = transition.position();
                respawnYaw = transition.yRot();
                respawnPitch = transition.xRot();
                usedPersonalRespawn = true;
            } else {
                LOGGER.info("假人 {} 的床/重生锚已失效或被阻挡，回退至默认复活点。", playerId);
            }
        }

        AvatarManager.unregister(playerId);
        server.getPlayerList().remove(deadPlayer);

        int healthLimit = com.angelavatar.mods.config.AvatarConfig.settings.healthLimit();
        AngelFakePlayer fresh = new AngelFakePlayer(server, respawnLevel, profile,
                createFullSkinClientInfo(), model.playerId(), model.displayName());
        fresh.setHome(home);
        loadPersistedPlayerData(server, fresh, profile);
        if (usedPersonalRespawn) {
            fresh.setRespawnPosition(prevRespawn, false);
        }

        FakeClientConnection fakeConn = new FakeClientConnection(net.minecraft.network.protocol.PacketFlow.SERVERBOUND);
        fakeConn.bindOwner(fresh);
        SUPPRESS_JOIN_BROADCAST.set(Boolean.TRUE);
        try {
            server.getPlayerList()
                    .placeNewPlayer(fakeConn, fresh, CommonListenerCookie.createInitial(profile, false));
        } finally {
            SUPPRESS_JOIN_BROADCAST.set(Boolean.FALSE);
        }
        if (fresh.connection != null) {
            fresh.connection.markClientLoaded();
        }
        // 必须在 placeNewPlayer 建立 connection 后再清除残余药水效果，避免 onEffectsRemoved 访问 null connection
        fresh.removeAllEffects();

        if (fresh.level() != respawnLevel) {
            fresh.teleportTo(respawnLevel, respawnPos.x, respawnPos.y, respawnPos.z,
                    java.util.Set.of(), respawnYaw, respawnPitch, false);
        } else {
            fresh.snapTo(respawnPos.x, respawnPos.y, respawnPos.z, respawnYaw, respawnPitch);
        }
        // P08：传送/落位后清零落差，否则 y=319 → y=201 的位移会立即结算摔落伤害
        clearFallState(fresh);
        fresh.setGameMode(GameType.SURVIVAL);
        fresh.setInvulnerable(com.angelavatar.mods.config.AvatarConfig.settings.invulnerable());
        fresh.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.MAX_HEALTH).setBaseValue(healthLimit);
        fresh.setHealth(healthLimit);
        fresh.getFoodData().setFoodLevel(20);
        fresh.getFoodData().setSaturation(5.0F);
        fresh.setAirSupply(fresh.getMaxAirSupply());
        if (restoredInventory != null) {
            var inv = fresh.getInventory();
            for (int i = 0; i < Math.min(restoredInventory.size(), inv.getContainerSize()); i++) {
                inv.setItem(i, restoredInventory.get(i));
            }
        }
        cleanupLegacyNametagTeam(server);
        modelBridge.restoreAfterRespawn(server, fresh, model, prevSnapshot);
        AvatarManager.register(fresh);
        AvatarStateStore.savePose(server, fresh);
        LOGGER.info("假人 {}（player_id={}）已以新实体(id={})在{}复活。",
                model.displayName(), playerId, fresh.getId(), usedPersonalRespawn ? "床/重生锚复活点" : "默认复活点");
    }

    /** 按 Minecraft ID 拉取对应账号的皮肤属性，写入假人 GameProfile（同时打上 angelavatar_fake 标记供客户端内置皮肤兜底识别）。 */
    private static GameProfile resolveSkin(MinecraftServer server, ModelEntry model, UUID uuid) {
        var builder = com.google.common.collect.ImmutableMultimap.<String, com.mojang.authlib.properties.Property>builder();
        builder.put("angelavatar_fake", new com.mojang.authlib.properties.Property("angelavatar_fake", "1"));
        boolean appliedTextures = false;
        var resolved = server.services().profileResolver().fetchByName(model.skinId());
        if (resolved.isPresent() && resolved.get().properties().containsKey("textures")) {
            builder.putAll(resolved.get().properties());
            appliedTextures = true;
            LOGGER.info("已为假人 {} 应用账号 {} 的皮肤。", model.displayName(), model.skinId());
        } else if (fetchMojangSkinProperties(model.skinId(), builder)) {
            appliedTextures = true;
            LOGGER.info("已通过 Mojang API 为离线服假人 {} 应用账号 {} 的皮肤。", model.displayName(), model.skinId());
        }
        if (!appliedTextures) {
            LOGGER.warn("无法拉取账号 {} 的皮肤，假人 {} 改用内置占位皮肤。", model.skinId(), model.displayName());
        }
        return new GameProfile(uuid, model.playerId(), new com.mojang.authlib.properties.PropertyMap(builder.build()));
    }

    /** 离线服兜底：直接请求 Mojang 公开接口拉取正版用户名对应的 textures 签名属性。 */
    private static boolean fetchMojangSkinProperties(
            String username,
            com.google.common.collect.ImmutableMultimap.Builder<String, com.mojang.authlib.properties.Property> builder) {
        if (username == null || username.isBlank()) {
            return false;
        }
        try {
            var uuidReq = java.net.http.HttpRequest.newBuilder()
                    .uri(java.net.URI.create("https://api.mojang.com/users/profiles/minecraft/"
                            + java.net.URLEncoder.encode(username.trim(), java.nio.charset.StandardCharsets.UTF_8)))
                    .timeout(java.time.Duration.ofSeconds(4))
                    .GET().build();
            var uuidResp = MOJANG_HTTP_CLIENT.send(uuidReq, java.net.http.HttpResponse.BodyHandlers.ofString());
            if (uuidResp.statusCode() != 200) {
                return false;
            }
            var uuidJson = com.google.gson.JsonParser.parseString(uuidResp.body()).getAsJsonObject();
            if (!uuidJson.has("id")) {
                return false;
            }
            String mojangId = uuidJson.get("id").getAsString();
            var profileReq = java.net.http.HttpRequest.newBuilder()
                    .uri(java.net.URI.create("https://sessionserver.mojang.com/session/minecraft/profile/"
                            + mojangId + "?unsigned=false"))
                    .timeout(java.time.Duration.ofSeconds(4))
                    .GET().build();
            var profileResp = MOJANG_HTTP_CLIENT.send(profileReq, java.net.http.HttpResponse.BodyHandlers.ofString());
            if (profileResp.statusCode() != 200) {
                return false;
            }
            var profileJson = com.google.gson.JsonParser.parseString(profileResp.body()).getAsJsonObject();
            if (!profileJson.has("properties") || !profileJson.get("properties").isJsonArray()) {
                return false;
            }
            boolean found = false;
            for (var el : profileJson.getAsJsonArray("properties")) {
                var obj = el.getAsJsonObject();
                String name = obj.has("name") ? obj.get("name").getAsString() : "";
                String value = obj.has("value") ? obj.get("value").getAsString() : "";
                String sig = obj.has("signature") && !obj.get("signature").isJsonNull()
                        ? obj.get("signature").getAsString() : null;
                if (!name.isEmpty() && !value.isEmpty()) {
                    builder.put(name, new com.mojang.authlib.properties.Property(name, value, sig));
                    if ("textures".equals(name)) {
                        found = true;
                    }
                }
            }
            return found;
        } catch (Exception e) {
            LOGGER.debug("Mojang API 拉取 {} 皮肤失败：{}", username, e.toString());
            return false;
        }
    }

    private static GameProfile createTaggedProfile(UUID uuid, String playerId) {
        var builder = com.google.common.collect.ImmutableMultimap.<String, com.mojang.authlib.properties.Property>builder();
        builder.put("angelavatar_fake", new com.mojang.authlib.properties.Property("angelavatar_fake", "1"));
        return new GameProfile(uuid, playerId, new com.mojang.authlib.properties.PropertyMap(builder.build()));
    }

    private static void place(MinecraftServer server, ServerLevel overworld, Vec3 home,
                              ModelEntry model, GameProfile profile, int healthLimit) {
        if (AvatarManager.findByPlayerId(model.playerId()).isPresent()) {
            return;
        }
        AngelFakePlayer player = new AngelFakePlayer(server, overworld, profile,
                createFullSkinClientInfo(), model.playerId(), model.displayName());
        player.setHome(home);

        // MC 26.1.2 中 PlayerList#placeNewPlayer 不再自动读盘，必须按原版 PrepareSpawnTask 流程显式加载 .dat 存档（恢复背包/装备/饰品/经验/状态）
        boolean loadedExisting = loadPersistedPlayerData(server, player, profile);

        FakeClientConnection fakeConn = new FakeClientConnection(net.minecraft.network.protocol.PacketFlow.SERVERBOUND);
        fakeConn.bindOwner(player);
        server.getPlayerList()
                .placeNewPlayer(fakeConn, player,
                        CommonListenerCookie.createInitial(profile, false));
        if (player.connection != null) {
            player.connection.markClientLoaded();
        }

        var savedOpt = AvatarStateStore.loadPose(server, model.playerId());
        if (savedOpt.isPresent()) {
            AvatarStateStore.SavedPose saved = savedOpt.get();
            ServerLevel targetLevel = overworld;
            for (ServerLevel lvl : server.getAllLevels()) {
                if (lvl.dimension().identifier().toString().equals(saved.dim())) {
                    targetLevel = lvl;
                    break;
                }
            }
            if (targetLevel != overworld) {
                player.teleportTo(targetLevel, saved.x(), saved.y(), saved.z(), java.util.Set.of(), saved.yaw(), saved.pitch(), false);
            } else {
                player.snapTo(saved.x(), saved.y(), saved.z(), saved.yaw(), saved.pitch());
            }
            AvatarStateStore.restoreRespawnConfig(server, player, saved);
        } else {
            player.snapTo(home.x, home.y, home.z);
        }
        clearFallState(player);
        player.setGameMode(GameType.SURVIVAL);
        player.setInvulnerable(com.angelavatar.mods.config.AvatarConfig.settings.invulnerable());
        player.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.MAX_HEALTH).setBaseValue(healthLimit);
        if (!loadedExisting || player.getHealth() <= 0.0F) {
            player.setHealth(healthLimit);
        } else if (player.getHealth() > healthLimit) {
            player.setHealth(healthLimit);
        }
        cleanupLegacyNametagTeam(server);
        com.angelavatar.mods.compat.model.ModelLoaderBridges.active().onInitialSpawn(player, model);
        AvatarManager.register(player);

        LOGGER.info("已生成假人 {}（player_id={}）于 ({}, {}, {})",
                model.displayName(), model.playerId(),
                Math.round(player.getX() * 10.0D) / 10.0D,
                Math.round(player.getY() * 10.0D) / 10.0D,
                Math.round(player.getZ() * 10.0D) / 10.0D);
    }

    /**
     * 按 MC 26.1.2 原版 {@code PrepareSpawnTask} 流程加载玩家 {@code .dat} 存档并触发 {@code PlayerLoadingEvent}，
     * 恢复原版物品栏与所有模组数据附件（如 Curios 饰品栏、Traveler's Backpack 等）。
     */
    private static boolean loadPersistedPlayerData(MinecraftServer server, AngelFakePlayer player, GameProfile profile) {
        boolean loadedExisting = false;
        try (net.minecraft.util.ProblemReporter.ScopedCollector reporter =
                     new net.minecraft.util.ProblemReporter.ScopedCollector(player.problemPath(), LOGGER)) {
            var input = server.getPlayerList()
                    .loadPlayerData(new net.minecraft.server.players.NameAndId(profile))
                    .map(tag -> net.minecraft.world.level.storage.TagValueInput.create(reporter, server.registryAccess(), tag));
            if (input.isPresent()) {
                player.load(input.get());
                loadedExisting = true;
                // P08：存档里的死亡状态（Health=0 / DeathTime / 落差）绝不允许带进新实体，
                // 否则新实体下一 tick 立即再死，形成每秒多次重建的死循环
                sanitizeLoadedLifeState(player);
            }
            net.neoforged.neoforge.event.EventHooks.firePlayerLoadingEvent(
                    player, server.getPlayerList(), player.getStringUUID());
        } catch (RuntimeException e) {
            LOGGER.warn("加载假人 {} 历史玩家存档失败，将以初始状态上线：{}", player.getPlayerId(), e.toString());
        }
        return loadedExisting;
    }

    /**
     * P08：清理从 playerdata 载入的"死亡残留"：血量 0、死亡动画计时、受击闪红、摔落落差。
     */
    private static void sanitizeLoadedLifeState(AngelFakePlayer player) {
        // 血量由调用方（place / respawnAfterDeath）显式设置为 healthLimit，这里不代填，避免复活后只剩 1 血
        player.deathTime = 0;
        player.hurtTime = 0;
        player.invulnerableTime = 0;
        clearFallState(player);
    }

    /** P08：清零摔落落差与竖直下落速度，避免传送/落位后立刻结算摔落伤害。 */
    private static void clearFallState(AngelFakePlayer player) {
        player.resetFallDistance();
        player.fallDistance = 0.0F;
        Vec3 motion = player.getDeltaMovement();
        if (motion.y < 0.0D) {
            player.setDeltaMovement(motion.x, 0.0D, motion.z);
        }
    }

    /**
     * P08：记录本次重建时间并判断是否熔断（同一 player_id 在 {@link #RESPAWN_WINDOW_MS} 内超过
     * {@link #MAX_RESPAWNS_PER_WINDOW} 次）。
     */
    private static boolean respawnCircuitOpen(String playerId) {
        long now = System.currentTimeMillis();
        Deque<Long> stamps = RESPAWN_TIMESTAMPS.computeIfAbsent(playerId, k -> new ArrayDeque<>());
        synchronized (stamps) {
            while (!stamps.isEmpty() && now - stamps.peekFirst() > RESPAWN_WINDOW_MS) {
                stamps.pollFirst();
            }
            stamps.addLast(now);
            return stamps.size() > MAX_RESPAWNS_PER_WINDOW;
        }
    }

    /** 构造开启全部 7 处皮肤外层（0x7F：帽子/外套/袖子/裤腿/披风）的客户端信息，确保 2D 皮肤第二层正常渲染。 */
    private static ClientInformation createFullSkinClientInfo() {
        return new ClientInformation(
                "zh_cn",
                8,
                net.minecraft.world.entity.player.ChatVisiblity.FULL,
                true,
                0x7F,
                net.minecraft.world.entity.player.Player.DEFAULT_MAIN_HAND,
                false,
                true,
                net.minecraft.server.level.ParticleStatus.ALL
        );
    }

    /** 清理旧版方案 A 遗留的隐藏名牌记分板队伍（改用客户端方案 B 显示中文名牌）。 */
    private static void cleanupLegacyNametagTeam(MinecraftServer server) {
        var scoreboard = server.getScoreboard();
        var team = scoreboard.getPlayerTeam("angelavatar_hide_name");
        if (team != null) {
            scoreboard.removePlayerTeam(team);
        }
    }
}
