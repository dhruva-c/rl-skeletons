package io.github.dhruvac.rlskeletons.ai;

import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.skeleton.AbstractSkeleton;

/** Source of actions for RLSkeletonGoal: fixed (M2), Python bridge (M3), ONNX (M7). */
public interface SkeletonPolicy {
	Action decide(AbstractSkeleton skeleton, LivingEntity target);
}
