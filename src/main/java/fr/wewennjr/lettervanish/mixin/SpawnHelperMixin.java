package fr.wewennjr.lettervanish.mixin;

import fr.wewennjr.lettervanish.VanishProtection;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.world.SpawnHelper;
import net.minecraft.world.chunk.WorldChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(SpawnHelper.class)
public abstract class SpawnHelperMixin {
	@Inject(method = "spawn", at = @At("HEAD"), cancellable = true)
	private static void lettervanish$suppressNaturalSpawns(ServerWorld world, WorldChunk chunk, SpawnHelper.Info info,
			boolean spawnAnimals, boolean spawnMonsters, boolean rare, CallbackInfo ci) {
		if (VanishProtection.SUPPRESS_NATURAL_SPAWNS && VanishProtection.ACTIVE
				&& VanishProtection.WORLDS.contains(world)) {
			ci.cancel();
		}
	}
}
