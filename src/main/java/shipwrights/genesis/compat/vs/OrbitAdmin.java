package shipwrights.genesis.compat.vs;

import com.mojang.brigadier.arguments.LongArgumentType;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import shipwrights.genesis.GenesisMod;

@Mod.EventBusSubscriber(modid = GenesisMod.MOD_ID)
public final class OrbitAdmin {
    @SubscribeEvent
    public static void register(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("genesisorbit")
                        .requires(s -> s.hasPermission(2) && VsCompat.tracking() != null)
                        .then(Commands.literal("status").executes(c -> {
                            var tracker = VsCompat.tracking();
                            if (tracker == null) return 0;
                            c.getSource().sendSuccess(() -> Component.literal(tracker.status()), false);
                            return 1;
                        }))
                        .then(Commands.literal("retry").then(
                                Commands.argument("group", LongArgumentType.longArg()).executes(c -> {
                                    var tracker = VsCompat.tracking();
                                    return tracker != null && tracker.retry(LongArgumentType.getLong(c, "group")) ? 1
                                                                                                                  : 0;
                                }))));
    }
}
