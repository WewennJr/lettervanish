package fr.wewennjr.lettervanish;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.server.command.CommandManager;

public class LetterVanish implements ModInitializer {
	public static final String MOD_ID = "lettervanish";

	private final LetterVanishManager manager = new LetterVanishManager();

	@Override
	public void onInitialize() {
		ServerTickEvents.END_SERVER_TICK.register(manager::tick);

		ServerLifecycleEvents.SERVER_STOPPING.register(manager::forceStop);

		CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) ->
				dispatcher.register(CommandManager.literal("lettervanish")
						.requires(src -> src.hasPermissionLevel(2))
						.then(CommandManager.literal("start")
								.executes(ctx -> manager.commandStart(ctx.getSource(), null))
								.then(CommandManager.argument("lettre", StringArgumentType.word())
										.executes(ctx -> manager.commandStart(
												ctx.getSource(),
												StringArgumentType.getString(ctx, "lettre")))))
						.then(CommandManager.literal("config")
								.then(CommandManager.argument("seconds",
												IntegerArgumentType.integer(1, LetterVanishManager.MAX_CYCLE_SECONDS))
										.executes(ctx -> manager.commandConfig(
												ctx.getSource(),
												IntegerArgumentType.getInteger(ctx, "seconds")))))
						.then(CommandManager.literal("stop")
								.executes(ctx -> manager.commandStop(ctx.getSource())))));
	}
}