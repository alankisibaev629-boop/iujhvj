package com.zombieapocalypse;

import com.mojang.logging.LogUtils;
import net.minecraft.world.entity.LivingEntity;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.eventbus.api.Event;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.fml.ModList;
import org.slf4j.Logger;

import java.lang.reflect.Method;
import java.util.function.Consumer;

/**
 * Совместимость с Timeless and Classics Zero (modid "tacz").
 * Подписка сделана через рефлексию: TaCZ НЕ нужен для сборки и запуска мода,
 * а если он установлен, каждый выстрел становится громким шумом.
 */
public final class TaczCompat {
    private static final Logger LOG = LogUtils.getLogger();
    private static final String[] EVENTS = {
            "com.tacz.guns.api.event.common.GunShootEvent",
            "com.tacz.guns.api.event.common.GunFireEvent"
    };

    private TaczCompat() {}

    @SuppressWarnings("unchecked")
    public static void register() {
        if (!ModList.get().isLoaded("tacz")) return;
        int hooked = 0;
        for (String name : EVENTS) {
            try {
                Class<?> raw = Class.forName(name);
                if (!Event.class.isAssignableFrom(raw)) continue;
                Method getter = shooterGetter(raw);
                if (getter == null) {
                    LOG.warn("[zombieapocalypse] {} найден, но метод стрелка не найден", name);
                    continue;
                }
                Class<Event> cls = (Class<Event>) raw;
                MinecraftForge.EVENT_BUS.addListener(EventPriority.NORMAL, false, cls, ev -> onShot(ev, getter));
                hooked++;
            } catch (ClassNotFoundException ignored) {
                // такого события в этой версии TaCZ нет
            } catch (Throwable t) {
                LOG.warn("[zombieapocalypse] Не удалось подписаться на {}: {}", name, t.toString());
            }
        }
        if (hooked > 0) LOG.info("[zombieapocalypse] TaCZ найден: выстрелы теперь слышат зомби ({} событий)", hooked);
        else LOG.warn("[zombieapocalypse] TaCZ установлен, но событие выстрела не найдено. Зомби не будут слышать выстрелы.");
    }

    /** Ищет в событии метод без аргументов, возвращающий LivingEntity (getShooter). */
    private static Method shooterGetter(Class<?> cls) {
        try {
            Method m = cls.getMethod("getShooter");
            if (LivingEntity.class.isAssignableFrom(m.getReturnType())) return m;
        } catch (NoSuchMethodException ignored) {
        }
        for (Method m : cls.getMethods()) {
            if (m.getParameterCount() == 0 && LivingEntity.class.isAssignableFrom(m.getReturnType())) return m;
        }
        return null;
    }

    private static void onShot(Event ev, Method getter) {
        try {
            if (getter.invoke(ev) instanceof LivingEntity shooter && !shooter.level().isClientSide) {
                double range = Config.GUN_RANGE.get();
                if (range > 0.0) {
                    ZombieMemory.of(shooter.level()).hear(shooter.position(), range, shooter.level().getGameTime());
                }
            }
        } catch (Throwable ignored) {
            // не ломаем игру из-за чужого мода
        }
    }
}
