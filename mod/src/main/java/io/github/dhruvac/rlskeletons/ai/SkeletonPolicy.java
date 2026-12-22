package io.github.dhruvac.rlskeletons.ai;

import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.skeleton.AbstractSkeleton;

/** Source of actions for RLSkeletonGoal: fixed (M2), Python bridge (train), trained network (M7). */
public interface SkeletonPolicy {
	Action decide(AbstractSkeleton skeleton, LivingEntity target);

	/**
	 * True if something else (the arena) decides when actions change; the goal then reads the policy
	 * every tick instead of every decision_interval ticks.
	 */
	default boolean externallyTimed() {
		return false;
	}

	/** RLSkeletonGoal started running for this skeleton (it has a target and a bow). */
	default void goalStarted(AbstractSkeleton skeleton) {
	}

	/** RLSkeletonGoal stopped for this skeleton. */
	default void goalStopped(AbstractSkeleton skeleton) {
	}

	/**
	 * The arena spawned this skeleton for a new episode (this tick is episode tick 0). Lets a policy
	 * align its decision ticks with the arena's, as in training.
	 */
	default void episodeStarted(AbstractSkeleton skeleton) {
	}
}
