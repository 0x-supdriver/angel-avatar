package com.angelavatar.mods.vision;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Set;

/** 单次视野的纯 Java 转译器。输入命中点相对眼睛的位移，输出不包含坐标。 */
final class SightSummary {
    enum Rank { FOOT, FOCUSED_DANGER, DANGER, FOCUS, FACILITY, RESOURCE, OTHER, BACKGROUND }
    private static final Set<String> NOISE = Set.of("minecraft:stone", "minecraft:deepslate",
            "minecraft:dirt", "minecraft:grass_block", "minecraft:sand", "minecraft:gravel",
            "minecraft:netherrack", "minecraft:end_stone", "minecraft:snow", "minecraft:snow_block");
    private record Bucket(String direction, String id) {}
    private record Entry(Rank rank, double distance, String direction, String id) {}
    private final ArrayList<Entry> entries = new ArrayList<>();
    private final HashMap<String, Integer> noise = new HashMap<>();
    private final double rightX, rightZ;

    SightSummary(double lookX, double lookZ, double yawDegrees) {
        double horizontal = Math.hypot(lookX, lookZ);
        // look × up 在竖直视角退化，保留 Minecraft 的水平 yaw。
        rightX = horizontal < 1e-6 ? -Math.cos(Math.toRadians(yawDegrees)) : -lookZ / horizontal;
        rightZ = horizontal < 1e-6 ? -Math.sin(Math.toRadians(yawDegrees)) : lookX / horizontal;
    }

    String direction(double dx, double dy, double dz, double distance) {
        double side = distance == 0 ? 0 : (dx * rightX + dz * rightZ) / distance;
        return (side >= .25 ? "右前方" : side <= -.25 ? "左前方" : "正前方")
                + (dy > 2.5 ? "上方" : dy < -2.5 ? "下方" : "")
                + (distance <= 2.5 ? "手边" : distance <= 6 ? "近处" : "远处");
    }

    void fan(String id, Rank rank, double dx, double dy, double dz, boolean focused) {
        if (rank == Rank.OTHER && NOISE.contains(id)) {
            noise.merge(id, 1, Integer::sum);
            return;
        }
        if (focused) return;
        double d = Math.sqrt(dx * dx + dy * dy + dz * dz);
        entries.add(new Entry(rank, d, direction(dx, dy, dz, d), id));
    }

    void focus(String id, boolean danger) {
        entries.add(new Entry(danger ? Rank.FOCUSED_DANGER : Rank.FOCUS, 0, "正盯着", id));
    }

    void foot(String where, String id) {
        entries.add(new Entry(Rank.FOOT, 0, where + "是", id));
    }

    static String name(String id) {
        if (!id.startsWith("minecraft:")) return id;
        StringBuilder out = new StringBuilder();
        boolean first = true;
        for (int i = 10; i < id.length(); i++) {
            char c = id.charAt(i);
            out.append(c == '_' ? ' ' : first ? Character.toUpperCase(c) : c);
            first = c == '_';
        }
        return out.toString();
    }

    String render(int rays, int limit) {
        var sorted = new ArrayList<>(entries);
        noise.forEach((id, count) -> {
            if (count * 5 >= rays * 4) sorted.add(new Entry(Rank.BACKGROUND, 0, "周围大多是", id));
        });
        sorted.sort(Comparator.comparing(Entry::rank).thenComparingDouble(Entry::distance));
        var seen = new HashSet<Bucket>();
        var result = new StringBuilder();
        String previous = null;
        int kept = 0;
        for (var e : sorted) {
            if (!seen.add(new Bucket(e.direction, e.id))) continue;
            boolean same = e.direction.equals(previous);
            boolean fan = switch (e.rank) {
                case DANGER, FACILITY, RESOURCE, OTHER -> true;
                default -> false;
            };
            String prefix = same ? "、" : (result.isEmpty() ? "" : "；") + e.direction + (fan ? "有" : "");
            if (!same && !"悬崖".equals(e.id)) prefix += " ";
            String label = name(e.id);
            if (result.length() + prefix.length() + label.length() + 1 > 100) continue;
            result.append(prefix).append(label);
            previous = e.direction;
            if (++kept >= limit) break;
        }
        return result.isEmpty() ? "望向远处，未见明显目标。" : result.append('。').toString();
    }
}
