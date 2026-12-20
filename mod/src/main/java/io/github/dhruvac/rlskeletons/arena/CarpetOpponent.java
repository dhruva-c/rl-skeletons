package io.github.dhruvac.rlskeletons.arena;

import carpet.patches.EntityPlayerMPFake;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

/**
 * The only class that touches Carpet. It is loaded only in train/vanilla mode, so the shipped mod
 * (infer mode) runs without Carpet installed.
 */
final class CarpetOpponent {
	private CarpetOpponent() {
	}

	/** Starts spawning the fake player. Carpet finishes it asynchronously on a later tick. */
	static boolean spawn(MinecraftServer server, String name, Vec3 pos) {
		if (EntityPlayerMPFake.isSpawningPlayer(name)) {
			return true;
		}
		return EntityPlayerMPFake.createFake(name, server, pos, 0.0, 0.0, Level.OVERWORLD, GameType.SURVIVAL, false);
	}
}
