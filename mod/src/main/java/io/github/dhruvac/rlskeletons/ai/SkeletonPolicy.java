package io.github.dhruvac.rlskeletons.ai;

import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.skeleton.AbstractSkeleton;

/** Source of actions for RLSkeletonGoal: fixed (M2), Python bridge (train), ONNX (M7). */
public interface SkeletonPolicy {
	Action decide(AbstractSkeleton skeleton, LivingEntity target);

	/**
	 * True if something else (the arena) decides when actions change; the goal then reads the policy
	 * every tick instead of every decision_interval ticks.
	 */
	default boolean externallyTimed() {
		return false;
	}
}
