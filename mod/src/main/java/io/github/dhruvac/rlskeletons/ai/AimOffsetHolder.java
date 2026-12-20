package io.github.dhruvac.rlskeletons.ai;

import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Implemented on AbstractSkeleton by mixin. While an offset is set, the skeleton's vanilla
 * performRangedAttack aims at (target position + offset) instead of the target position.
 */
public interface AimOffsetHolder {
	void rlskeletons$setAimOffset(@Nullable Vec3 offset);
}
