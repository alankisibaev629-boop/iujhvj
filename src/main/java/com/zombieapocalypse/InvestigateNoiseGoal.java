package com.zombieapocalypse;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;

import java.util.EnumSet;

/**
 * Зомби слышит шум (шаги, чавканье, добыча и ломание блоков, двери, выстрелы, взрывы)
 * и идёт проверять место, если у него нет цели. Далёкие звуки (выстрелы слышно на 100 блоков)
 * он проходит этапами по ~30 блоков, потому что поиск пути ограничен дальностью.
 * На месте он осматривается несколько секунд. Места с известными ловушками не проверяет.
 */
public class InvestigateNoiseGoal extends Goal {
    private static final double STEP = 30.0;

    private final Zombie mob;
    private int lastNoise = -1;
    private int pendingNoise = -1;
    private Vec3 spot = Vec3.ZERO;
    private int timeout;
    private int retries;
    private int linger;
    private boolean arrived;

    public InvestigateNoiseGoal(Zombie mob) {
        this.mob = mob;
        this.setFlags(EnumSet.of(Flag.MOVE));
    }

    @Override
    public boolean canUse() {
        if (mob.getTarget() != null || mob.getRandom().nextInt(15) != 0) return false;
        ZombieMemory mem = ZombieMemory.of(mob.level());
        ZombieMemory.Noise n = mem.nearestNoise(mob.position(), mob.level().getGameTime());
        if (n == null || n.id == lastNoise) return false;
        if (mem.hazardNear(n.pos, 0.0)) {
            lastNoise = n.id; // выучено: туда соваться опасно
            return false;
        }
        pendingNoise = n.id;
        // Подходим не точно в точку, а с разбросом, чтобы стая не шла кучкой.
        spot = n.pos.add((mob.getRandom().nextDouble() - 0.5) * 6.0, 0, (mob.getRandom().nextDouble() - 0.5) * 6.0);
        return true;
    }

    @Override
    public boolean canContinueToUse() {
        if (mob.getTarget() != null || --timeout <= 0) return false;
        return !arrived || linger > 0;
    }

    @Override
    public void start() {
        lastNoise = pendingNoise;
        timeout = 1600;
        retries = 0;
        linger = 60;
        arrived = false;
        moveStep();
    }

    @Override
    public void tick() {
        double dx = spot.x - mob.getX(), dz = spot.z - mob.getZ();
        if (dx * dx + dz * dz <= 36.0) { // дошли: стоим и осматриваемся
            arrived = true;
            mob.getNavigation().stop();
            linger--;
            if (linger % 20 == 0) {
                mob.getLookControl().setLookAt(mob.getX() + (mob.getRandom().nextDouble() - 0.5) * 16.0,
                        mob.getEyeY(), mob.getZ() + (mob.getRandom().nextDouble() - 0.5) * 16.0);
            }
        } else if (mob.getNavigation().isDone()) {
            moveStep();
        }
    }

    @Override
    public void stop() {
        mob.getNavigation().stop();
    }

    /** Следующий этап пути: напрямую к точке, а если далеко, то на 30 блоков в её сторону. */
    private void moveStep() {
        Vec3 me = mob.position();
        double dx = spot.x - me.x, dz = spot.z - me.z;
        double dist = Math.sqrt(dx * dx + dz * dz);
        double tx = spot.x, ty = spot.y, tz = spot.z;
        if (dist > STEP + 2.0) {
            tx = me.x + dx / dist * STEP;
            tz = me.z + dz / dist * STEP;
            BlockPos probe = BlockPos.containing(tx, me.y, tz);
            if (!mob.level().isLoaded(probe)) {
                timeout = 0; // дальше мир не загружен
                return;
            }
            BlockPos ground = mob.level().getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, probe);
            ty = ground.getY();
        }
        if (!mob.getNavigation().moveTo(tx, ty, tz, 1.0) && ++retries > 6) timeout = 0;
    }
}
