package com.zombieapocalypse;

import net.minecraftforge.common.ForgeConfigSpec;

/** Настройки: config/zombieapocalypse-common.toml */
public final class Config {
    public static final ForgeConfigSpec SPEC;

    public static final ForgeConfigSpec.DoubleValue FOLLOW_RANGE, SMELL_RANGE, ALERT_RANGE;
    public static final ForgeConfigSpec.IntValue MEMORY_TICKS, SWARM_SIZE, KILL_ZONE_THRESHOLD, PLAN_BUDGET;
    public static final ForgeConfigSpec.IntValue HORDE_MIN_TICKS, HORDE_MAX_TICKS, HORDE_SIZE;
    public static final ForgeConfigSpec.DoubleValue STEP_WALK_RANGE, STEP_SPRINT_RANGE, STEP_SNEAK_RANGE, EAT_RANGE,
            MINE_RANGE, BREAK_RANGE, DOOR_RANGE, GUN_RANGE;
    public static final ForgeConfigSpec.BooleanValue SUN_PROOF, BREAK_DOORS, PACK_ALERT, HORDES, DAY_SCALING;

    static {
        ForgeConfigSpec.Builder b = new ForgeConfigSpec.Builder();

        b.push("ai");
        FOLLOW_RANGE = b.comment("Дальность, на которой зомби замечают цель (блоки)")
                .defineInRange("followRange", 48.0, 16.0, 128.0);
        SMELL_RANGE = b.comment("Дальность 'нюха': зомби чует игрока даже без прямой видимости")
                .defineInRange("smellRange", 24.0, 0.0, 96.0);
        ALERT_RANGE = b.comment("Радиус, в котором зомби зовёт стаю при обнаружении игрока")
                .defineInRange("alertRange", 24.0, 0.0, 96.0);
        PACK_ALERT = b.comment("Звать остальных зомби, когда нашёл цель").define("packAlert", true);
        MEMORY_TICKS = b.comment("Сколько тиков зомби помнят опасное место (12000 = 10 минут)")
                .defineInRange("memoryTicks", 12000, 600, 720000);
        KILL_ZONE_THRESHOLD = b.comment("Сколько убийств рядом с игроком превращают его позицию в 'зону смерти'")
                .defineInRange("killZoneThreshold", 3, 1, 12);
        SWARM_SIZE = b.comment("Размер стаи, при котором зомби бросаются в атаку несмотря на зону смерти")
                .defineInRange("swarmSize", 5, 2, 30);
        PLAN_BUDGET = b.comment("Максимум перепланирований маршрута за тик на весь сервер (защита от лагов)")
                .defineInRange("planBudgetPerTick", 6, 1, 64);
        BREAK_DOORS = b.comment("Зомби ломают и открывают двери на любой сложности").define("breakDoors", true);
        b.pop();

        b.push("hearing");
        b.comment("Дальность слышимости звуков в блоках. Услышав, зомби идут проверять место.");
        STEP_WALK_RANGE = b.defineInRange("stepWalkRange", 8.0, 0.0, 128.0);
        STEP_SPRINT_RANGE = b.defineInRange("stepSprintRange", 18.0, 0.0, 128.0);
        STEP_SNEAK_RANGE = b.defineInRange("stepSneakRange", 2.0, 0.0, 128.0);
        EAT_RANGE = b.comment("Чавканье при еде (питьё вдвое тише)").defineInRange("eatRange", 14.0, 0.0, 128.0);
        MINE_RANGE = b.comment("Звук добычи блока (пока копаешь)").defineInRange("mineRange", 16.0, 0.0, 128.0);
        BREAK_RANGE = b.comment("Звук сломанного блока").defineInRange("breakRange", 26.0, 0.0, 128.0);
        DOOR_RANGE = b.comment("Двери, люки, калитки, сундуки").defineInRange("doorRange", 10.0, 0.0, 128.0);
        GUN_RANGE = b.comment("Выстрел из оружия Timeless and Classics Zero (TaCZ)")
                .defineInRange("gunRange", 100.0, 0.0, 256.0);
        b.pop();

        b.push("apocalypse");
        SUN_PROOF = b.comment("Зомби не горят на солнце").define("sunProof", true);
        DAY_SCALING = b.comment("Зомби становятся сильнее с каждым днём мира (до 60-го дня)")
                .define("dayScaling", true);
        HORDES = b.comment("Ночные орды рядом с игроками").define("hordes", true);
        HORDE_MIN_TICKS = b.comment("Минимум тиков между ордами")
                .defineInRange("hordeMinTicks", 6000, 600, 1000000);
        HORDE_MAX_TICKS = b.comment("Максимум тиков между ордами")
                .defineInRange("hordeMaxTicks", 18000, 600, 1000000);
        HORDE_SIZE = b.comment("Размер орды").defineInRange("hordeSize", 8, 1, 60);
        b.pop();

        SPEC = b.build();
    }

    private Config() {}
}
