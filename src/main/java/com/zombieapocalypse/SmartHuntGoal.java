package com.zombieapocalypse;

import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.pathfinder.Node;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;

/**
 * Главный мозг зомби. Вместо "бежать по кратчайшей к игроку" каждый зомби сам выбирает
 * точки маршрута (waypoints) согласно своему стилю и опыту стаи:
 *  - FLANK_LEFT / FLANK_RIGHT: заходят сбоку по спирали;
 *  - ENCIRCLE: занимают свой сектор вокруг цели, образуя кольцо;
 *  - STALKER: прячутся за укрытиями, пока игрок смотрит на них, и замирают в тени;
 *  - DIRECT: идут напрямую, но всё равно обходят выученные ловушки.
 * Общие правила для всех:
 *  - не ведут маршрут через места, где кто-то уже погиб/пострадал (память стаи);
 *  - если рядом с игроком много убитых зомби (зона смерти), стая собирается и ждёт подкрепления,
 *    а когда набралась критическая масса, бросается разом;
 *  - при застревании меняют сторону обхода.
 */
public class SmartHuntGoal extends Goal {

    private enum Style { DIRECT, FLANK_LEFT, FLANK_RIGHT, ENCIRCLE, STALKER }

    private static final double[] OFFSETS = {0.0, 0.35, -0.35, 0.8, -0.8};

    private final Zombie mob;
    private final Style style;
    private int replan;
    private int hold;
    private int holdSpent;
    private int stuck;
    private boolean flip;
    private Vec3 lastPos = Vec3.ZERO;

    public SmartHuntGoal(Zombie mob) {
        this.mob = mob;
        this.style = Style.values()[mob.getRandom().nextInt(Style.values().length)];
        this.setFlags(EnumSet.of(Flag.MOVE));
    }

    @Override
    public boolean canUse() {
        LivingEntity t = mob.getTarget();
        return t != null && t.isAlive() && mob.distanceToSqr(t) > 16.0;
    }

    @Override
    public boolean canContinueToUse() {
        LivingEntity t = mob.getTarget();
        return t != null && t.isAlive() && mob.distanceToSqr(t) > 9.0;
    }

    @Override
    public void start() {
        replan = 0;
        hold = 0;
        holdSpent = 0;
        stuck = 0;
        lastPos = mob.position();
        if (Config.PACK_ALERT.get()) alertPack();
    }

    @Override
    public void stop() {
        mob.getNavigation().stop();
    }

    @Override
    public void tick() {
        LivingEntity t = mob.getTarget();
        if (t == null) return;
        ZombieMemory mem = ZombieMemory.of(mob.level());

        if (hold > 0) { // выжидаем (укрытие / сбор стаи)
            hold--;
            mob.getNavigation().stop();
            mob.getLookControl().setLookAt(t, 30.0F, 30.0F);
            if (style == Style.STALKER && hold > 0 && !watched(t)) hold = 0;
            return;
        }

        if (mob.getNavigation().isDone() && replan > 8) replan = 8;

        if (--replan <= 0) {
            if (ApocalypseEvents.planBudget > 0) {
                ApocalypseEvents.planBudget--;
                plan(t, mem);
                replan = 25 + mob.getRandom().nextInt(20);
            } else {
                replan = 2;
            }
        } else if (mob.tickCount % 10 == 0) {
            // Пока идём: если кто-то только что ошибся на нашем пути, перестраиваем маршрут.
            Path p = mob.getNavigation().getPath();
            if (p != null && !pathSafe(p, mem)) replan = 0;
        }

        if (mob.tickCount % 20 == 0) checkStuck();
    }

    // ───────── Планирование ─────────

    private void plan(LivingEntity t, ZombieMemory mem) {
        Vec3 me = mob.position();
        Vec3 tp = t.position();
        double dist = Math.sqrt(horizSqr(me, tp));
        List<Zombie> pack = pack(t);
        boolean swarm = pack.size() >= Config.SWARM_SIZE.get();

        // 1. Зона смерти у игрока: не лезем поодиночке, собираемся в стаю.
        if (!swarm && dist < 30 && mem.killWeight(tp, 10.0) >= Config.KILL_ZONE_THRESHOLD.get()) {
            regroup(pack, tp, mem);
            return;
        }

        // 2. Игрок выше/ниже или совсем близко: идём напрямую (с проверкой на ловушки).
        if (Math.abs(tp.y - me.y) > 5.0 || dist < 7.0) {
            approachDirect(t, mem, dist);
            return;
        }

        // 3. Сталкер: прячется от взгляда.
        if (style == Style.STALKER && !swarm && dist > 8.0 && watched(t)) {
            if (!t.hasLineOfSight(mob) && holdSpent < 160) {
                hold = 20;
                holdSpent += 20;
                return;
            }
            Vec3 cover = findCover(t, mem);
            if (cover != null && moveTo(cover, mem)) return;
        }

        // 4. Обходной маршрут по кольцу вокруг цели.
        Vec3 base = ringPoint(t, me, dist, pack, swarm);
        for (double off : OFFSETS) {
            if (moveTo(rotateAround(tp, base, flip ? -off : off), mem)) return;
        }
        approachDirect(t, mem, dist);
    }

    private void approachDirect(LivingEntity t, ZombieMemory mem, double dist) {
        Path p = mob.getNavigation().createPath(t, 0);
        if (p != null && (dist < 8.0 || pathSafe(p, mem))) {
            mob.getNavigation().moveTo(p, 1.0);
            return;
        }
        // Прямая дорога через ловушку: ищем объезд с разных сторон.
        Vec3 tp = t.position();
        double r = Math.max(3.0, dist * 0.7);
        for (double a = 0.6; a <= 2.4; a += 0.6) {
            for (int s = -1; s <= 1; s += 2) {
                double ang = Math.atan2(mob.getZ() - tp.z, mob.getX() - tp.x) + a * s;
                Vec3 cand = new Vec3(tp.x + Math.cos(ang) * r, tp.y, tp.z + Math.sin(ang) * r);
                if (moveTo(cand, mem)) return;
            }
        }
        hold = 30; // безопасного пути нет — ждём, а не идём в выученную ловушку
    }

    private void regroup(List<Zombie> pack, Vec3 tp, ZombieMemory mem) {
        Vec3 c = Vec3.ZERO;
        for (Zombie z : pack) c = c.add(z.position());
        c = c.scale(1.0 / Math.max(1, pack.size()));
        Vec3 dir = new Vec3(c.x - tp.x, 0, c.z - tp.z);
        if (dir.lengthSqr() < 1.0E-4) dir = new Vec3(1, 0, 0);
        dir = dir.normalize();
        Vec3 gather = new Vec3(tp.x + dir.x * 17.0, tp.y, tp.z + dir.z * 17.0);
        if (horizSqr(mob.position(), gather) < 16.0) {
            hold = 40; // уже на месте сбора, ждём подкрепление
        } else if (!moveTo(gather, mem)) {
            hold = 20;
        }
    }

    private Vec3 ringPoint(LivingEntity t, Vec3 me, double dist, List<Zombie> pack, boolean swarm) {
        Vec3 tp = t.position();
        double angleMe = Math.atan2(me.z - tp.z, me.x - tp.x);
        double k = Mth.clamp((dist - 6.0) / 14.0, 0.0, 1.0); // чем дальше, тем сильнее обход
        if (swarm) k *= 0.35;
        double sign = flip ? -1.0 : 1.0;
        double angle = angleMe;
        switch (style) {
            case FLANK_LEFT -> angle += 0.9 * k * sign;
            case FLANK_RIGHT -> angle -= 0.9 * k * sign;
            case ENCIRCLE -> {
                int i = Math.max(0, pack.indexOf(mob));
                int n = Math.max(1, pack.size());
                double slot = (Math.PI * 2.0 * i) / n + t.getId() * 0.7;
                double diff = slot - angleMe;
                diff = Math.atan2(Math.sin(diff), Math.cos(diff));
                angle += diff * 0.6 * k;
            }
            case STALKER -> angle += 0.45 * k * ((mob.getId() & 1) == 0 ? 1.0 : -1.0) * sign;
            default -> angle += (mob.getRandom().nextDouble() - 0.5) * 0.3 * k;
        }
        double radius = Math.max(2.5, dist * 0.78);
        return new Vec3(tp.x + Math.cos(angle) * radius, tp.y, tp.z + Math.sin(angle) * radius);
    }

    private static Vec3 rotateAround(Vec3 c, Vec3 p, double off) {
        double dx = p.x - c.x, dz = p.z - c.z;
        double cs = Math.cos(off), sn = Math.sin(off);
        return new Vec3(c.x + dx * cs - dz * sn, p.y, c.z + dx * sn + dz * cs);
    }

    /** Идти в точку: проверяет проходимость, достижимость и память об опасностях. */
    private boolean moveTo(Vec3 want, ZombieMemory mem) {
        BlockPos g = standable(mob.level(), want.x, want.z, want.y);
        if (g == null) {
            g = standable(mob.level(), want.x, want.z, mob.getY());
            if (g == null) return false;
        }
        Vec3 goal = Vec3.atBottomCenterOf(g);
        if (!mem.segmentSafe(mob.position(), goal)) return false;
        Path p = mob.getNavigation().createPath(g, 1);
        if (p == null || !p.canReach() || !pathSafe(p, mem)) return false;
        mob.getNavigation().moveTo(p, 1.0);
        return true;
    }

    private boolean pathSafe(Path p, ZombieMemory mem) {
        int end = Math.min(p.getNodeCount(), p.getNextNodeIndex() + 14);
        for (int i = p.getNextNodeIndex(); i < end; i++) {
            Node n = p.getNode(i);
            if (mem.hazardNear(new Vec3(n.x + 0.5, n.y, n.z + 0.5), 0.0)) return false;
        }
        return true;
    }

    // ───────── Тактика ─────────

    /** Игрок смотрит в нашу сторону и видит нас. */
    private boolean watched(LivingEntity t) {
        Vec3 look = t.getViewVector(1.0F).normalize();
        Vec3 toMob = mob.getEyePosition().subtract(t.getEyePosition()).normalize();
        return look.dot(toMob) > 0.6 && t.hasLineOfSight(mob);
    }

    /** Ищет точку рядом, которая скрыта от глаз игрока и не дальше от него, чем мы сейчас. */
    private Vec3 findCover(LivingEntity t, ZombieMemory mem) {
        Level level = mob.level();
        Vec3 eye = t.getEyePosition();
        double myDist = mob.distanceTo(t);
        Vec3 best = null;
        double bestScore = Double.MAX_VALUE;
        for (int i = 0; i < 10; i++) {
            double x = mob.getX() + (mob.getRandom().nextDouble() - 0.5) * 14.0;
            double z = mob.getZ() + (mob.getRandom().nextDouble() - 0.5) * 14.0;
            BlockPos g = standable(level, x, z, mob.getY());
            if (g == null) continue;
            Vec3 spot = Vec3.atBottomCenterOf(g);
            double d = Math.sqrt(spot.distanceToSqr(t.position()));
            if (d > myDist + 1.0 || d < 7.0) continue;
            Vec3 head = spot.add(0, 1.6, 0);
            ClipContext ctx = new ClipContext(eye, head, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, t);
            if (level.clip(ctx).getType() == HitResult.Type.MISS) continue; // видно игроку
            if (!mem.segmentSafe(mob.position(), spot)) continue;
            if (d < bestScore) {
                bestScore = d;
                best = spot;
            }
        }
        return best;
    }

    private List<Zombie> pack(LivingEntity t) {
        List<Zombie> list = mob.level().getEntitiesOfClass(Zombie.class, mob.getBoundingBox().inflate(28.0),
                z -> z.isAlive() && z.getTarget() == t && ApocalypseEvents.isSmart(z));
        list.sort(Comparator.comparingInt(Entity::getId));
        return list;
    }

    private void alertPack() {
        LivingEntity t = mob.getTarget();
        if (t == null) return;
        double r = Config.ALERT_RANGE.get();
        List<Zombie> idle = mob.level().getEntitiesOfClass(Zombie.class, mob.getBoundingBox().inflate(r),
                z -> z != mob && z.isAlive() && z.getTarget() == null && ApocalypseEvents.isSmart(z));
        for (Zombie z : idle) z.setTarget(t);
    }

    private void checkStuck() {
        double moved = mob.position().distanceToSqr(lastPos);
        lastPos = mob.position();
        if (mob.getNavigation().isInProgress() && moved < 0.3) {
            if (++stuck >= 2) {      // застряли: меняем сторону обхода и прыгаем
                stuck = 0;
                flip = !flip;
                replan = 0;
                mob.getJumpControl().jump();
            }
        } else {
            stuck = 0;
        }
    }

    // ───────── Утилиты ─────────

    private static double horizSqr(Vec3 a, Vec3 b) {
        double dx = a.x - b.x, dz = a.z - b.z;
        return dx * dx + dz * dz;
    }

    /** Ближайшая по вертикали клетка, где можно стоять (твёрдый пол, 2 клетки воздуха, нет жидкости). */
    private static BlockPos standable(Level level, double x, double z, double yRef) {
        int bx = Mth.floor(x), bz = Mth.floor(z);
        int baseY = Mth.floor(yRef);
        for (int dy = 3; dy >= -6; dy--) {
            BlockPos pos = new BlockPos(bx, baseY + dy, bz);
            if (!level.isLoaded(pos)) return null;
            BlockPos below = pos.below();
            BlockState floor = level.getBlockState(below);
            if (floor.getCollisionShape(level, below).isEmpty() || !floor.getFluidState().isEmpty()) continue;
            if (!level.getBlockState(pos).getCollisionShape(level, pos).isEmpty()) continue;
            if (!level.getFluidState(pos).isEmpty()) continue;
            if (!level.getBlockState(pos.above()).getCollisionShape(level, pos.above()).isEmpty()) continue;
            return pos;
        }
        return null;
    }
}
