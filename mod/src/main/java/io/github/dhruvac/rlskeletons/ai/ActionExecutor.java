package io.github.dhruvac.rlskeletons.ai;

import io.github.dhruvac.rlskeletons.config.RLConfig;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.util.DefaultRandomPos;
import net.minecraft.world.entity.monster.skeleton.AbstractSkeleton;
import net.minecraft.world.phys.Vec3;

/**
 * Applies the movement part of an action every tick (spec §7.1). Strafing is relative to the
 * skeleton's facing, so the skeleton is turned toward the target each tick exactly as vanilla
 * RangedBowAttackGoal does while strafing (mob.lookAt with 30° limits).
 *
 * Sign convention (verified in 26.4 source): MoveControl.strafe(forwards, right) feeds `right`
 * into Mob.xxa, and positive xxa moves the entity to its LEFT (LocalPlayer sets xxa from the
 * left-key impulse). So strafe left is strafe(0, +s) and strafe right is strafe(0, -s).
 */
final class ActionExecutor {
	private static final double BLOCKED_PROBE = 0.6;

	private final AbstractSkeleton mob;
	private final RLConfig config;
	private boolean pathingAway;

	ActionExecutor(AbstractSkeleton mob, RLConfig config) {
		this.mob = mob;
		this.config = config;
	}

	void reset() {
		this.pathingAway = false;
	}

	void apply(Action action, LivingEntity target, boolean lineOfSight) {
		float s = this.config.strafeSpeed;
		this.mob.getLookControl().setLookAt(target, 30.0F, 30.0F);
		if (action.movement() != ActionSpace.RETREAT) {
			this.pathingAway = false;
		}

		switch (action.movement()) {
			case ActionSpace.APPROACH -> {
				if (lineOfSight) {
					this.strafe(target, s, 0.0F);
				} else {
					this.mob.getNavigation().moveTo(target, this.config.pathSpeed);
				}
			}
			case ActionSpace.RETREAT -> this.retreat(target, s);
			case ActionSpace.STRAFE_LEFT -> this.strafe(target, 0.0F, s);
			case ActionSpace.STRAFE_RIGHT -> this.strafe(target, 0.0F, -s);
			case ActionSpace.HOLD -> this.strafe(target, 0.0F, 0.0F);
			default -> throw new IllegalStateException("bad movement " + action.movement());
		}
	}

	private void strafe(LivingEntity target, float forwards, float left) {
		this.mob.getNavigation().stop();
		this.mob.getMoveControl().strafe(forwards, left);
		if (this.mob.getControlledVehicle() instanceof Mob vehicle) {
			vehicle.lookAt(target, 30.0F, 30.0F);
		}
		this.mob.lookAt(target, 30.0F, 30.0F);
	}

	private void retreat(LivingEntity target, float s) {
		if (this.pathingAway) {
			if (!this.mob.getNavigation().isDone()) {
				return;
			}
			this.pathingAway = false;
		}
		if (!this.isBlockedBehind(target)) {
			this.strafe(target, -s, 0.0F);
			return;
		}
		Vec3 away = DefaultRandomPos.getPosAway(this.mob, this.config.retreatPathDistance, 7, target.position());
		if (away != null && this.mob.getNavigation().moveTo(away.x, away.y, away.z, this.config.pathSpeed)) {
			this.pathingAway = true;
		} else {
			this.strafe(target, 0.0F, 0.0F);
		}
	}

	/** True if a solid block is directly behind the skeleton (in the direction away from the target). */
	private boolean isBlockedBehind(LivingEntity target) {
		double dx = this.mob.getX() - target.getX();
		double dz = this.mob.getZ() - target.getZ();
		double len = Math.sqrt(dx * dx + dz * dz);
		if (len < 1.0E-4) {
			return false;
		}
		return !this.mob.level().noCollision(
			this.mob, this.mob.getBoundingBox().move(dx / len * BLOCKED_PROBE, 0.0, dz / len * BLOCKED_PROBE)
		);
	}
}
