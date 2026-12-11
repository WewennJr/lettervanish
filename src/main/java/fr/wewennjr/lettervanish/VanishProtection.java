package fr.wewennjr.lettervanish;

import net.minecraft.server.world.ServerWorld;

import java.util.Set;

public final class VanishProtection {
	public static final boolean PROTECT_BLOCK_ATTACHED = true;
	public static final boolean SUPPRESS_NATURAL_SPAWNS = true;

	public static volatile boolean ACTIVE = false;
	public static volatile Set<ServerWorld> WORLDS = Set.of();

	private VanishProtection() {
	}
}
