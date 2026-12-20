package io.github.dhruvac.rlskeletons.arena;

import carpet.fakes.ServerPlayerInterface;
import carpet.helpers.EntityPlayerActionPack;
import carpet.helpers.EntityPlayerActionPack.Action;
import carpet.helpers.EntityPlayerActionPack.ActionType;
import carpet.patches.EntityPlayerMPFake;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

/**
 * The only class that touches Carpet. It is loaded only in train/vanilla mode, so the shipped mod
 * (infer mode) runs without Carpet installed. Drives the fake player through Carpet's action pack
 * (the API behind {@code /player}), never through chat commands (spec §8).
 */
final class CarpetOpponent implements OpponentInput {
	private final EntityPlayerActionPack pack;
	private boolean using;

	CarpetOpponent(ServerPlayer player) {
		this.pack = ((ServerPlayerInterface) player).getActionPack();
	}

	/** Starts spawning the fake player. Carpet finishes it asynchronously on a later tick. */
	static boolean spawn(MinecraftServer server, String name, Vec3 pos) {
		if (EntityPlayerMPFake.isSpawningPlayer(name)) {
			return true;
		}
		return EntityPlayerMPFake.createFake(name, server, pos, 0.0, 0.0, Level.OVERWORLD, GameType.SURVIVAL, false);
	}

	@Override
	public void move(float forward, float strafeLeft, boolean sprint) {
		this.pack.setForward(forward);
		this.pack.setStrafing(strafeLeft); // Carpet's strafing feeds xxa: positive = left
		this.pack.setSprinting(sprint);
	}

	@Override
	public void lookAt(Vec3 pos) {
		this.pack.lookAt(pos);
	}

	@Override
	public void attack() {
		this.pack.start(ActionType.ATTACK, Action.once());
	}

	@Override
	public void jump() {
		this.pack.start(ActionType.JUMP, Action.once());
	}

	@Override
	public void setUsing(boolean use) {
		if (use != this.using) {
			// continuous use = holding right-click; stopping releases the item (lowers the shield)
			this.pack.start(ActionType.USE, use ? Action.continuous() : null);
			this.using = use;
		}
	}

	@Override
	public void stop() {
		this.pack.stopAll();
		this.using = false;
	}
}
