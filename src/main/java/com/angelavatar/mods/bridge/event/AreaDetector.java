package com.angelavatar.mods.bridge.event;

import com.angelavatar.mods.bridge.BridgeManager;
import com.angelavatar.mods.bridge.event.AreaTransitions.Site;
import com.angelavatar.mods.bridge.event.AreaTransitions.Terrain;
import com.angelavatar.mods.bridge.telemetry.TelemetryIds;
import com.angelavatar.mods.config.EventConfig;
import com.angelavatar.mods.entity.AngelFakePlayer;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.BoundingBox;

/** 复用在线遥测调度，每 10 tick 只读已加载区块。跨维度或更换实体时重建基线。 */
public final class AreaDetector {
    private final AreaTransitions transitions = new AreaTransitions();
    private final Map<Site, BoundingBox> boxes = new HashMap<>();
    private ServerLevel level;
    private int entityId;
    private long next;

    public void tick(AngelFakePlayer fake, long tick, EventConfig config) {
        if (!fake.isAlive()) {
            level = null;
            return;
        }
        if (fake.level() != level || fake.getId() != entityId) {
            transitions.reset();
            boxes.clear();
            level = fake.level();
            entityId = fake.getId();
            next = tick;
        }
        if (tick < next) return;
        next = tick + 10;
        boolean structures = config.rules().get(EventRegistry.STRUCTURE_CHANGED).enabled();
        boolean terrain = config.rules().get(EventRegistry.ENVIRONMENT_CHANGED).enabled() && level.canHaveWeather();
        if (!structures) boxes.clear();
        if (!structures && !terrain) {
            transitions.reset();
            return;
        }
        var pos = fake.blockPosition();
        var chunk = level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
        if (chunk == null) return;
        String dim = TelemetryIds.of(level.dimension().identifier());
        var sites = transitions.structures(dim, structures ? structuresAt(chunk, pos) : null);
        var environment = transitions.environment(dim, terrain ? terrainAt(chunk, fake) : null);
        if (sites != null) BridgeManager.sendGameEvent(fake.getPlayerId(), sites);
        if (environment != null) BridgeManager.sendGameEvent(fake.getPlayerId(), environment);
    }

    private Set<Site> structuresAt(LevelChunk chunk, BlockPos pos) {
        var references = chunk.getAllReferences();
        if (references.isEmpty()) {
            boxes.clear();
            return Set.of();
        }
        var registry = level.registryAccess().lookupOrThrow(Registries.STRUCTURE);
        var referenced = new HashSet<Site>();
        var inside = new HashSet<Site>();
        for (var entry : references.entrySet()) {
            var id = registry.getKey(entry.getKey());
            if (id == null) continue;
            var it = entry.getValue().iterator();
            while (it.hasNext()) {
                long start = it.nextLong();
                var site = new Site(TelemetryIds.of(id), start);
                referenced.add(site);
                var box = boxes.get(site);
                if (box == null) {
                    // StructureManager 的常规查询可能同步加载起始区块。
                    var origin = level.getChunkSource().getChunkNow(ChunkPos.getX(start), ChunkPos.getZ(start));
                    if (origin == null) continue;
                    var structure = origin.getStartForStructure(entry.getKey());
                    if (structure == null || !structure.isValid()) continue;
                    box = structure.getBoundingBox();
                    boxes.put(site, box);
                }
                if (large(box.getXSpan(), box.getZSpan()) && box.isInside(pos)) inside.add(site);
            }
        }
        boxes.keySet().retainAll(referenced);
        return inside;
    }

    static boolean large(int width, int length) {
        return Math.max(width, length) >= 32;
    }

    private Terrain terrainAt(LevelChunk chunk, AngelFakePlayer fake) {
        if (fake.isUnderWater()) return Terrain.UNCERTAIN;
        var eye = BlockPos.containing(fake.getEyePosition());
        int sky = level.getBrightness(LightLayer.SKY, eye);
        int top = chunk.getHeight(Heightmap.Types.OCEAN_FLOOR, eye.getX(), eye.getZ());
        return classify(sky, top - eye.getY(), () -> hasCover(chunk, eye, top));
    }

    // SKY 原始天空光不随昼夜和火把变化。洞口保留缓冲带，以免反复触发。
    static Terrain classify(int sky, int depth, BooleanSupplier naturalCover) {
        if (sky >= 12 || depth <= 2) return Terrain.SURFACE;
        if (sky > 4 || depth < 8) return Terrain.UNCERTAIN;
        return naturalCover.getAsBoolean() ? Terrain.CAVE : Terrain.UNCERTAIN;
    }

    private static boolean hasCover(LevelChunk chunk, BlockPos eye, int top) {
        // 检查地表向下六格，排除树冠、普通屋顶和空中平台。
        var cursor = eye.mutable();
        int natural = 0;
        for (int y = top; y > top - 6; y--) {
            var block = chunk.getBlockState(cursor.setY(y));
            if (block.is(BlockTags.BASE_STONE_OVERWORLD) || block.is(BlockTags.DIRT)
                    || block.is(BlockTags.SAND) || block.is(BlockTags.TERRACOTTA)) {
                if (++natural >= 3) return true;
            }
        }
        return false;
    }
}
