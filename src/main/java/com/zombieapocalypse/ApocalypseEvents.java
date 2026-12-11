package com.zombieapocalypse;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.util.Mth;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.goal.BreakDoorGoal;
import net.minecraft.world.entity.ai.goal.WrappedGoal;
import net.minecraft.world.entity.ai.goal.target.NearestAttackableTargetGoal;
import net.minecraft.world.entity.ai.navigation.GroundPathNavigation;
import net.minecraft.world.entity.monster.Drowned;
import net.minecraft.world.entity.monster.ZombifiedPiglin;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.AbstractArrow;
import net.minecraft.world.item.UseAnim;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.EntityJoinLevelEvent;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import net.minecraftforge.event.entity.living.LivingEvent;
import net.minecraftforge.event.entity.living.LivingFallEvent;
import net.minecraftforge.event.entity.living.LivingEntityUseItemEvent;
import net.minecraftforge.event.entity.living.LivingHurtEvent;
import net.minecraftforge.event.entity.player.PlayerContainerEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.event.level.BlockEvent;
import net.minecraftforge.event.level.ExplosionEvent;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;

/** Все игровые события мода: внедрение ИИ, обучение на ошибках, шум, орды, команды. */
@Mod.EventBusSubscriber(modid = ZombieApocalypse.MODID)
public final class ApocalypseEvents {

    private static final UUID HP_ID = UUID.fromString("5b2a0f0e-6f1d-4c7a-9a52-0d3b7c1e0a01");
    private static final UUID DMG_ID = UUID.fromString("5b2a0f0e-6f1d-4c7a-9a52-0d3b7c1e0a02");
    private static final UUID SPD_ID = UUID.fromString("5b2a0f0e-6f1d-4c7a-9a52-0d3b7c1e0a03");

    /** Сколько перепланирований маршрута осталось в этом тике (защита от лагов). */
    public static int planBudget = 6;

    private static final Map<ResourceKey<Level>, Long> NEXT_HORDE = new HashMap<>();
    private static final Map<Zombie, Vec3> LAST_GROUND = new WeakHashMap<>();
    private static final Map<ServerPlayer, Vec3> LAST_STEP = new WeakHashMap<>();

    private ApocalypseEvents() {}

    /** Умные только обычные зомби и их варианты (не свинозомби и не утопленники). */
    public static boolean isSmart(Zombie z) {
        return !(z instanceof ZombifiedPiglin) && !(z instanceof Drowned);
    }

    // ───────── Внедрение ИИ ─────────

    @SubscribeEvent
    public static void onJoin(EntityJoinLevelEvent e) {
        if (e.getLevel().isClientSide() || !(e.getEntity() instanceof Zombie z) || !isSmart(z)) return;
        for (WrappedGoal g : z.goalSelector.getAvailableGoals()) {
            if (g.getGoal() instanceof SmartHuntGoal) return; // уже добавлено
        }

        AttributeInstance follow = z.getAttribute(Attributes.FOLLOW_RANGE);
        if (follow != null) follow.setBaseValue(Config.FOLLOW_RANGE.get());

        z.goalSelector.addGoal(1, new SmartHuntGoal(z));
        z.goalSelector.addGoal(6, new InvestigateNoiseGoal(z));

        double smell = Config.SMELL_RANGE.get();
        z.targetSelector.addGoal(2, new NearestAttackableTargetGoal<>(z, Player.class, 10, false, false,
                p -> z.distanceToSqr(p) <= smell * smell));

        if (Config.BREAK_DOORS.get() && z.getNavigation() instanceof GroundPathNavigation nav) {
            nav.setCanOpenDoors(true);
            z.goalSelector.addGoal(1, new BreakDoorGoal(z, d -> true));
        }

        if (Config.DAY_SCALING.get()) {
            double bonus = Math.min(e.getLevel().getDayTime() / 24000.0, 60.0) / 60.0;
            addModifier(z, Attributes.MAX_HEALTH, HP_ID, "za_hp", bonus * 12.0);
            addModifier(z, Attributes.ATTACK_DAMAGE, DMG_ID, "za_dmg", bonus * 3.0);
            addModifier(z, Attributes.MOVEMENT_SPEED, SPD_ID, "za_spd", bonus * 0.03);
            z.setHealth(z.getMaxHealth());
        }
    }

    private static void addModifier(Zombie z, net.minecraft.world.entity.ai.attributes.Attribute attr,
                                    UUID id, String name, double amount) {
        AttributeInstance inst = z.getAttribute(attr);
        if (inst != null && inst.getModifier(id) == null && amount > 0.0) {
            inst.addPermanentModifier(new AttributeModifier(id, name, amount, AttributeModifier.Operation.ADDITION));
        }
    }

    // ───────── Тик живых существ: солнце + запоминание "последней твёрдой земли" ─────────

    @SubscribeEvent
    public static void onLivingTick(LivingEvent.LivingTickEvent e) {
        if (!(e.getEntity() instanceof Zombie z) || z.level().isClientSide || !isSmart(z)) return;
        if (z.onGround() && z.tickCount % 2 == 0) LAST_GROUND.put(z, z.position());
        if (Config.SUN_PROOF.get() && z.isOnFire() && z.level().isDay()
                && z.level().canSeeSky(z.blockPosition()) && z.getLastHurtByMob() == null && !z.isInLava()
                && !z.level().getBlockState(z.blockPosition()).is(BlockTags.FIRE)) {
            z.clearFire();
        }
    }

    // ───────── Обучение на ошибках ─────────

    private static ZombieMemory.Kind hazardKind(DamageSource s) {
        if (s.is(DamageTypes.LAVA)) return ZombieMemory.Kind.LAVA;
        if (s.is(DamageTypes.IN_FIRE) || s.is(DamageTypes.HOT_FLOOR)) return ZombieMemory.Kind.FIRE;
        if (s.is(DamageTypes.FALL)) return ZombieMemory.Kind.FALL;
        if (s.is(DamageTypes.CACTUS) || s.is(DamageTypes.SWEET_BERRY_BUSH) || s.is(DamageTypes.FREEZE)) {
            return ZombieMemory.Kind.TRAP;
        }
        if (s.is(DamageTypeTags.IS_EXPLOSION)) return ZombieMemory.Kind.TRAP;
        if (s.getEntity() == null && s.getDirectEntity() instanceof AbstractArrow) return ZombieMemory.Kind.TRAP; // раздатчик
        return null;
    }

    @SubscribeEvent
    public static void onHurt(LivingHurtEvent e) {
        LivingEntity victim = e.getEntity();
        if (victim.level().isClientSide) return;
        DamageSource s = e.getSource();
        long now = victim.level().getGameTime();

        if (s.getEntity() instanceof Player p) { // бой шумит
            ZombieMemory.of(victim.level()).hear(p.position(), 18.0, now);
        }
        if (victim instanceof Zombie z && isSmart(z)) {
            ZombieMemory.Kind k = hazardKind(s);
            if (k != null && k != ZombieMemory.Kind.FALL) { // падение учитываем отдельно, по месту обрыва
                ZombieMemory.of(z.level()).learn(k, z.position(), now);
            }
        }
    }

    @SubscribeEvent
    public static void onFall(LivingFallEvent e) {
        if (e.getEntity() instanceof Zombie z && !z.level().isClientSide && isSmart(z) && e.getDistance() > 3.5F) {
            Vec3 edge = LAST_GROUND.getOrDefault(z, z.position());
            ZombieMemory.of(z.level()).learn(ZombieMemory.Kind.FALL, edge, z.level().getGameTime());
        }
    }

    @SubscribeEvent
    public static void onDeath(LivingDeathEvent e) {
        if (!(e.getEntity() instanceof Zombie z) || z.level().isClientSide || !isSmart(z)) return;
        if (e.getSource().getEntity() instanceof Player) {
            ZombieMemory.of(z.level()).learn(ZombieMemory.Kind.KILL, z.position(), z.level().getGameTime());
        }
    }

    // ───────── Шум ─────────

    @SubscribeEvent
    public static void onBlockBreak(BlockEvent.BreakEvent e) {
        if (e.getLevel() instanceof ServerLevel l) {
            ZombieMemory.of(l).hear(Vec3.atCenterOf(e.getPos()), Config.BREAK_RANGE.get(), l.getGameTime());
        }
    }

    @SubscribeEvent
    public static void onBlockPlace(BlockEvent.EntityPlaceEvent e) {
        if (e.getLevel() instanceof ServerLevel l) {
            ZombieMemory.of(l).hear(Vec3.atCenterOf(e.getPos()), 12.0, l.getGameTime());
        }
    }

    @SubscribeEvent
    public static void onExplosion(ExplosionEvent.Start e) {
        if (e.getLevel() instanceof ServerLevel l) {
            ZombieMemory.of(l).hear(e.getExplosion().getPosition(), 64.0, l.getGameTime());
        }
    }

    /** Шаги: идущий игрок шумит, бегущий шумит сильнее, крадущийся почти бесшумен. */
    @SubscribeEvent
    public static void onPlayerTick(TickEvent.PlayerTickEvent e) {
        if (e.phase != TickEvent.Phase.END || !(e.player instanceof ServerPlayer p) || p.tickCount % 10 != 0) return;
        Vec3 now = p.position();
        Vec3 prev = LAST_STEP.put(p, now);
        if (prev == null || !p.onGround() || p.isPassenger() || p.isSpectator() || p.isInWater()) return;
        double dx = now.x - prev.x, dz = now.z - prev.z;
        if (dx * dx + dz * dz < 0.25) return; // стоит на месте
        double range = p.isSprinting() ? Config.STEP_SPRINT_RANGE.get()
                : p.isCrouching() ? Config.STEP_SNEAK_RANGE.get() : Config.STEP_WALK_RANGE.get();
        if (range > 0.0) ZombieMemory.of(p.level()).hear(now, range, p.level().getGameTime());
    }

    /** Чавканье: пока игрок ест (или пьёт), его слышно. */
    @SubscribeEvent
    public static void onUseTick(LivingEntityUseItemEvent.Tick e) {
        if (!(e.getEntity() instanceof ServerPlayer p) || p.tickCount % 4 != 0) return;
        UseAnim anim = e.getItem().getUseAnimation();
        double range = anim == UseAnim.EAT ? Config.EAT_RANGE.get()
                : anim == UseAnim.DRINK ? Config.EAT_RANGE.get() * 0.5 : 0.0;
        if (range > 0.0) ZombieMemory.of(p.level()).hear(p.position(), range, p.level().getGameTime());
    }

    /** Скрежет кирки: слышно, пока блок ещё добывается, а не только когда сломан. */
    @SubscribeEvent
    public static void onMining(PlayerEvent.BreakSpeed e) {
        Player p = e.getEntity();
        if (p.level().isClientSide || p.tickCount % 8 != 0) return;
        e.getPosition().ifPresent(pos ->
                ZombieMemory.of(p.level()).hear(Vec3.atCenterOf(pos), Config.MINE_RANGE.get(), p.level().getGameTime()));
    }

    @SubscribeEvent
    public static void onRightClickBlock(PlayerInteractEvent.RightClickBlock e) {
        if (e.getLevel().isClientSide()) return;
        net.minecraft.world.level.block.Block b = e.getLevel().getBlockState(e.getPos()).getBlock();
        if (b instanceof DoorBlock || b instanceof TrapDoorBlock || b instanceof FenceGateBlock) {
            ZombieMemory.of(e.getLevel()).hear(Vec3.atCenterOf(e.getPos()), Config.DOOR_RANGE.get(),
                    e.getLevel().getGameTime());
        }
    }

    @SubscribeEvent
    public static void onContainerOpen(PlayerContainerEvent.Open e) {
        if (e.getEntity() instanceof ServerPlayer p) {
            ZombieMemory.of(p.level()).hear(p.position(), Config.DOOR_RANGE.get(), p.level().getGameTime());
        }
    }

    // ───────── Тик мира: память и орды ─────────

    @SubscribeEvent
    public static void onLevelTick(TickEvent.LevelTickEvent e) {
        if (e.phase != TickEvent.Phase.END || !(e.level instanceof ServerLevel level)) return;
        planBudget = Config.PLAN_BUDGET.get();
        long now = level.getGameTime();
        if (now % 200 == 0) ZombieMemory.of(level).prune(now);
        if (now % 40 == 0 && Config.HORDES.get() && level.dimension() == Level.OVERWORLD) tickHorde(level, now);
    }

    private static long randomInterval(ServerLevel level) {
        int min = Config.HORDE_MIN_TICKS.get();
        int max = Math.max(min + 1, Config.HORDE_MAX_TICKS.get());
        return min + level.random.nextInt(max - min);
    }

    private static void tickHorde(ServerLevel level, long now) {
        if (level.isDay() || level.players().isEmpty()) return;
        long next = NEXT_HORDE.computeIfAbsent(level.dimension(), k -> now + randomInterval(level));
        if (now < next) return;
        NEXT_HORDE.put(level.dimension(), now + randomInterval(level));
        List<ServerPlayer> players = level.players().stream()
                .filter(p -> p.isAlive() && !p.isSpectator() && !p.isCreative()).toList();
        if (players.isEmpty()) return;
        spawnHorde(level, players.get(level.random.nextInt(players.size())), Config.HORDE_SIZE.get());
    }

    public static int spawnHorde(ServerLevel level, ServerPlayer target, int size) {
        int spawned = 0;
        for (int i = 0; i < size; i++) {
            for (int attempt = 0; attempt < 12; attempt++) {
                double ang = level.random.nextDouble() * Math.PI * 2.0;
                double d = 26.0 + level.random.nextDouble() * 14.0;
                int x = Mth.floor(target.getX() + Math.cos(ang) * d);
                int z = Mth.floor(target.getZ() + Math.sin(ang) * d);
                if (!level.hasChunkAt(new BlockPos(x, 64, z))) continue;
                int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
                BlockPos pos = new BlockPos(x, y, z);
                BlockPos below = pos.below();
                if (!level.getBlockState(below).isFaceSturdy(level, below, Direction.UP)
                        || !level.getFluidState(pos).isEmpty()) continue;
                Zombie zombie = EntityType.ZOMBIE.create(level);
                if (zombie == null) continue;
                zombie.moveTo(x + 0.5, y, z + 0.5, level.random.nextFloat() * 360.0F, 0.0F);
                zombie.finalizeSpawn(level, level.getCurrentDifficultyAt(pos), MobSpawnType.EVENT, null, null);
                level.addFreshEntity(zombie);
                zombie.setTarget(target);
                spawned++;
                break;
            }
        }
        if (spawned > 0) target.sendSystemMessage(Component.literal("§cОрда зомби приближается..."));
        return spawned;
    }

    @SubscribeEvent
    public static void onServerStopped(ServerStoppedEvent e) {
        ZombieMemory.clearAll();
        NEXT_HORDE.clear();
        LAST_GROUND.clear();
        LAST_STEP.clear();
    }

    // ───────── Команды ─────────

    @SubscribeEvent
    public static void onCommands(RegisterCommandsEvent e) {
        e.getDispatcher().register(Commands.literal("zombieai")
                .requires(s -> s.hasPermission(2))
                .then(Commands.literal("horde")
                        .executes(c -> horde(c.getSource(), Config.HORDE_SIZE.get()))
                        .then(Commands.argument("size", IntegerArgumentType.integer(1, 60))
                                .executes(c -> horde(c.getSource(), IntegerArgumentType.getInteger(c, "size")))))
                .then(Commands.literal("memory").executes(c -> {
                    String text = ZombieMemory.of(c.getSource().getLevel()).summary();
                    c.getSource().sendSuccess(() -> Component.literal(text), false);
                    return 1;
                }))
                .then(Commands.literal("forget").executes(c -> {
                    ZombieMemory.of(c.getSource().getLevel()).clear();
                    c.getSource().sendSuccess(() -> Component.literal("Зомби всё забыли."), true);
                    return 1;
                })));
    }

    private static int horde(CommandSourceStack src, int size) throws CommandSyntaxException {
        ServerPlayer p = src.getPlayerOrException();
        int n = spawnHorde(p.serverLevel(), p, size);
        src.sendSuccess(() -> Component.literal("Орда: появилось зомби — " + n), true);
        return n;
    }
}
