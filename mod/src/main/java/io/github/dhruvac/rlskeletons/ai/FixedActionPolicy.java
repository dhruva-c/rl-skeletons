package io.github.dhruvac.rlskeletons.ai;

import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.skeleton.AbstractSkeleton;

/** Always returns the same action. Used to test the hook before a real policy exists. */
public record FixedActionPolicy(Action action) implements SkeletonPolicy {
	@Override
	public Action decide(AbstractSkeleton skeleton, LivingEntity target) {
		return this.action;
	}
}
