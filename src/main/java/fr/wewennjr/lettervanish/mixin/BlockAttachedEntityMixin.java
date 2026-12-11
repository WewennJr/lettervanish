package fr.wewennjr.lettervanish.mixin;

import fr.wewennjr.lettervanish.VanishProtection;
import net.minecraft.entity.decoration.BlockAttachedEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(BlockAttachedEntity.class)
public abstract class BlockAttachedEntityMixin {
	@Inject(method = "tick", at = @At("HEAD"), cancellable = true)
	private void lettervanish$protectDuringCycle(CallbackInfo ci) {
		if (VanishProtection.PROTECT_BLOCK_ATTACHED && VanishProtection.ACTIVE) {
			ci.cancel();
		}
	}
}
