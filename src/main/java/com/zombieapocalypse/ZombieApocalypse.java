package com.zombieapocalypse;

import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.config.ModConfig;
import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;

/** Точка входа мода. События регистрируются автоматически через @Mod.EventBusSubscriber. */
@Mod(ZombieApocalypse.MODID)
public class ZombieApocalypse {
    public static final String MODID = "zombieapocalypse";

    public ZombieApocalypse() {
        ModLoadingContext.get().registerConfig(ModConfig.Type.COMMON, Config.SPEC);
        FMLJavaModLoadingContext.get().getModEventBus().addListener(this::commonSetup);
    }

    private void commonSetup(FMLCommonSetupEvent e) {
        e.enqueueWork(TaczCompat::register);
    }
}
