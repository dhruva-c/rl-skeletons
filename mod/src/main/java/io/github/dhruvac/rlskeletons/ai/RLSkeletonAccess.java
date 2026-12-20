package io.github.dhruvac.rlskeletons.ai;

import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/** Implemented on AbstractSkeleton by mixin. */
public interface RLSkeletonAccess {
	/**
	 * While an offset is set, the skeleton's vanilla performRangedAttack aims at
	 * (target position + offset) instead of the target position.
	 */
	void rlskeletons$setAimOffset(@Nullable Vec3 offset);

	/** Our goal if this skeleton currently holds a bow in train/infer mode, else null. */
	@Nullable RLSkeletonGoal rlskeletons$goal();
}
