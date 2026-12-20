package io.github.dhruvac.rlskeletons.arena;

import net.minecraft.world.phys.Vec3;

/** Player inputs the opponent controller can press. Implemented over Carpet's action pack. */
interface OpponentInput {
	/** Movement keys for the next tick: forward and left in [−1, 1]. */
	void move(float forward, float strafeLeft, boolean sprint);

	void lookAt(Vec3 pos);

	/** One left-click (hits whatever is under the crosshair on the next tick). */
	void attack();

	/** One jump (only takes effect on the ground). */
	void jump();

	/** Hold or release right-click (raises or lowers the shield). */
	void setUsing(boolean use);

	/** Release every key. */
	void stop();
}
