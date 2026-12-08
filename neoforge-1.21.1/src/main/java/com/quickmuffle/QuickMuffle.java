package com.quickmuffle;

import com.mojang.logging.LogUtils;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import org.slf4j.Logger;

@Mod(value = QuickMuffle.MOD_ID, dist = Dist.CLIENT)
public class QuickMuffle {
    public static final String MOD_ID = "quickmuffle";
    public static final Logger LOGGER = LogUtils.getLogger();

    public QuickMuffle(IEventBus modEventBus, ModContainer modContainer) {
        QuickMuffleClient.init(modEventBus);
    }
}
