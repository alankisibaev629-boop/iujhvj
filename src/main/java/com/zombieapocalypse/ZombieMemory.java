package com.zombieapocalypse;

import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Общая память всех зомби в измерении ("коллективный разум").
 * Любая ошибка одного зомби (лава, огонь, обрыв, взрыв, ловушка) сразу известна всем остальным.
 * Также хранит зоны смерти (где игрок убил много зомби) и услышанные шумы.
 */
public final class ZombieMemory {

    public enum Kind {
        LAVA(4.0, true), FIRE(3.0, true), FALL(3.0, true), TRAP(4.0, true), KILL(8.0, false);

        public final double radius;
        public final boolean hazard;

        Kind(double radius, boolean hazard) {
            this.radius = radius;
            this.hazard = hazard;
        }
    }

    public static final class Zone {
        public final Kind kind;
        public final Vec3 pos;
        public int weight = 1;
        public long expires;

        Zone(Kind kind, Vec3 pos, long expires) {
            this.kind = kind;
            this.pos = pos;
            this.expires = expires;
        }
    }

    public static final class Noise {
        public int id;
        public final Vec3 pos;
        public double range;
        public long expires;

        Noise(int id, Vec3 pos, double range, long expires) {
            this.id = id;
            this.pos = pos;
            this.range = range;
            this.expires = expires;
        }
    }

    private static final Map<ResourceKey<Level>, ZombieMemory> ALL = new HashMap<>();

    public static ZombieMemory of(Level level) {
        return ALL.computeIfAbsent(level.dimension(), k -> new ZombieMemory());
    }

    public static void clearAll() {
        ALL.clear();
    }

    private final List<Zone> zones = new ArrayList<>();
    private final List<Noise> noises = new ArrayList<>();
    private int noiseCounter = 0;

    /** Запомнить опасное место. Повторные события рядом усиливают вес и продлевают память. */
    public void learn(Kind kind, Vec3 pos, long now) {
        double merge = kind == Kind.KILL ? 6.0 : 2.5;
        long ttl = Config.MEMORY_TICKS.get();
        for (Zone z : zones) {
            if (z.kind == kind && z.pos.distanceToSqr(pos) < merge * merge) {
                z.weight = Math.min(z.weight + 1, 12);
                z.expires = now + ttl;
                return;
            }
        }
        if (zones.size() >= 300) zones.remove(0);
        zones.add(new Zone(kind, pos, now + ttl));
    }

    /** Есть ли рядом с точкой выученная опасность (с запасом pad). */
    public boolean hazardNear(Vec3 p, double pad) {
        for (Zone z : zones) {
            if (!z.kind.hazard) continue;
            double r = z.kind.radius + pad;
            if (p.distanceToSqr(z.pos) < r * r) return true;
        }
        return false;
    }

    /** Безопасен ли прямой отрезок: ни одна точка не попадает в опасную зону. */
    public boolean segmentSafe(Vec3 a, Vec3 b) {
        if (zones.isEmpty()) return true;
        double len = a.distanceTo(b);
        int steps = Math.max(1, (int) Math.ceil(len / 2.0));
        for (int i = 0; i <= steps; i++) {
            if (hazardNear(a.lerp(b, i / (double) steps), 0.0)) return false;
        }
        return true;
    }

    /** Суммарный вес зон смерти вокруг точки. */
    public int killWeight(Vec3 p, double r) {
        int sum = 0;
        for (Zone z : zones) {
            if (z.kind == Kind.KILL && p.distanceToSqr(z.pos) < r * r) sum += z.weight;
        }
        return sum;
    }

    /** Звук: зомби в пределах range блоков могут пойти проверить. */
    public void hear(Vec3 pos, double range, long now) {
        for (Noise n : noises) {
            if (n.pos.distanceToSqr(pos) < 16.0) {
                n.expires = now + 600;
                if (range > n.range * 1.5) n.id = ++noiseCounter; // заметно громче: зомби, уже проверявшие место, придут снова
                n.range = Math.max(n.range, range);
                return;
            }
        }
        if (noises.size() >= 40) noises.remove(0);
        noises.add(new Noise(++noiseCounter, pos, range, now + 600));
    }

    public Noise nearestNoise(Vec3 from, long now) {
        Noise best = null;
        double bestD = Double.MAX_VALUE;
        for (Noise n : noises) {
            if (n.expires < now) continue;
            double d = from.distanceToSqr(n.pos);
            if (d < n.range * n.range && d < bestD) {
                bestD = d;
                best = n;
            }
        }
        return best;
    }

    public void prune(long now) {
        zones.removeIf(z -> z.expires < now);
        noises.removeIf(n -> n.expires < now);
    }

    public void clear() {
        zones.clear();
        noises.clear();
    }

    public String summary() {
        int[] c = new int[Kind.values().length];
        for (Zone z : zones) c[z.kind.ordinal()]++;
        StringBuilder sb = new StringBuilder("Память зомби: ");
        for (Kind k : Kind.values()) sb.append(k.name()).append('=').append(c[k.ordinal()]).append(' ');
        return sb.append("шумов=").append(noises.size()).toString();
    }
}
