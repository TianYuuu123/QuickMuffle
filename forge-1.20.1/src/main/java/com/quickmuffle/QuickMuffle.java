package com.quickmuffle;

import com.mojang.logging.LogUtils;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.IExtensionPoint;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.fml.loading.FMLEnvironment;
import org.slf4j.Logger;

@Mod(QuickMuffle.MOD_ID)
public class QuickMuffle {
    public static final String MOD_ID = "quickmuffle";
    public static final Logger LOGGER = LogUtils.getLogger();

    public QuickMuffle(FMLJavaModLoadingContext context) {
        // Mark as 100% client-side only so joining vanilla/modded servers never fails version checks
        context.registerExtensionPoint(
                IExtensionPoint.DisplayTest.class,
                () -> new IExtensionPoint.DisplayTest(
                        () -> IExtensionPoint.DisplayTest.IGNORESERVERONLY,
                        (remote, isServer) -> true
                )
        );

        if (FMLEnvironment.dist == Dist.CLIENT) {
            QuickMuffleClient.init(context.getModEventBus());
        }
    }
}
