package io.github.dhruvac.rlskeletons.obs;

import io.github.dhruvac.rlskeletons.Protocol;
import io.github.dhruvac.rlskeletons.ai.Action;
import io.github.dhruvac.rlskeletons.ai.ActionSpace;
import io.github.dhruvac.rlskeletons.ai.RLSkeletonAccess;
import io.github.dhruvac.rlskeletons.ai.RLSkeletonGoal;
import net.minecraft.tags.ItemTags;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.skeleton.AbstractSkeleton;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;

/**
 * Builds the 44-float observation (spec §6) in the skeleton's local frame: forward = horizontal
 * direction from skeleton to target, left = forward rotated 90° to the left, up = +y. In Minecraft
 * coordinates (x east, z south) left of (fx, fz) is (fz, −fx). Every feature is clipped to [−1, 1].
 *
 * Layout (keep in sync with trainer/protocol.py):
 *  0-2 target rel. position (fwd, up, left) /32 | 3 distance /32 | 4-6 target velocity /0.5
 *  7 on ground | 8 sprinting | 9 blocking | 10-12 held: sword, bow, other
 *  13 skeleton health | 14 target health | 15 line of sight | 16 ticks since seen /60
 *  17 draw progress /20 | 18 cooldown / attack interval | 19-34 rays /16 | 35 height diff /8
 *  36-40 previous movement | 41 previous fire | 42 previous lead bin /5
 *  43 skeleton has this target (vanilla targeting; actions only take effect while 1)
 */
public final class ObservationBuilder {
	public static final int RAYS = 16;
	public static final double RAY_LENGTH = 16.0;
	private static final int TARGET_FEATURES = 10; // 0-9, frozen in obs_mode "fair" while unseen

	private final boolean fair;
	private final float[] lastSeenTarget = new float[TARGET_FEATURES];
	private boolean haveLastSeen;

	public ObservationBuilder(String obsMode) {
		this.fair = obsMode.equals("fair");
	}

	public void reset() {
		this.haveLastSeen = false;
	}

	/**
	 * @param lineOfSight     skeleton can see the target this tick
	 * @param ticksSinceSeen  0 while visible
	 * @param previous        the action applied during the last decision period
	 */
	public float[] build(AbstractSkeleton skeleton, LivingEntity target, boolean lineOfSight, int ticksSinceSeen, Action previous) {
		float[] o = new float[Protocol.OBS_DIM];

		double rx = target.getX() - skeleton.getX();
		double ry = target.getY() - skeleton.getY();
		double rz = target.getZ() - skeleton.getZ();
		double horiz = Math.sqrt(rx * rx + rz * rz);
		double fx, fz;
		if (horiz > 1.0E-6) {
			fx = rx / horiz;
			fz = rz / horiz;
		} else { // directly above/below: use the skeleton's facing
			float yaw = skeleton.getYRot() * Mth.DEG_TO_RAD;
			fx = -Mth.sin(yaw);
			fz = Mth.cos(yaw);
		}
		double lx = fz, lz = -fx;

		o[0] = s(rx * fx + rz * fz, 32);
		o[1] = s(ry, 32);
		o[2] = s(rx * lx + rz * lz, 32);
		o[3] = s(Math.sqrt(rx * rx + ry * ry + rz * rz), 32);
		Vec3 v = MotionTracker.velocity(target); // not x - xo: wrong for real players (see MotionTracker)
		double vx = v.x, vy = v.y, vz = v.z;
		o[4] = s(vx * fx + vz * fz, 0.5);
		o[5] = s(vy, 0.5);
		o[6] = s(vx * lx + vz * lz, 0.5);
		o[7] = b(target.onGround());
		o[8] = b(target.isSprinting());
		o[9] = b(target.isBlocking());
		ItemStack held = target.getMainHandItem();
		boolean sword = held.is(ItemTags.SWORDS), bow = held.is(Items.BOW);
		o[10] = b(sword);
		o[11] = b(bow);
		o[12] = b(!sword && !bow);

		if (this.fair) {
			if (lineOfSight || !this.haveLastSeen) {
				System.arraycopy(o, 0, this.lastSeenTarget, 0, TARGET_FEATURES);
				this.haveLastSeen = true;
			} else {
				System.arraycopy(this.lastSeenTarget, 0, o, 0, TARGET_FEATURES);
			}
		}

		o[13] = s(skeleton.getHealth(), skeleton.getMaxHealth());
		o[14] = s(target.getHealth(), target.getMaxHealth());
		o[15] = b(lineOfSight);
		o[16] = s(ticksSinceSeen, 60);
		o[17] = skeleton.isUsingItem() ? s(skeleton.getTicksUsingItem(), RLSkeletonGoal.FULL_DRAW_TICKS) : 0.0F;
		RLSkeletonGoal goal = ((RLSkeletonAccess) skeleton).rlskeletons$goal();
		o[18] = goal == null || goal.attackInterval() <= 0 ? 0.0F : s(goal.cooldownRemaining(), goal.attackInterval());

		Vec3 eye = skeleton.getEyePosition();
		for (int i = 0; i < RAYS; i++) {
			double a = 2.0 * Math.PI * i / RAYS; // from forward, turning left
			double dx = fx * Math.cos(a) + lx * Math.sin(a);
			double dz = fz * Math.cos(a) + lz * Math.sin(a);
			Vec3 end = eye.add(dx * RAY_LENGTH, 0.0, dz * RAY_LENGTH);
			HitResult hit = skeleton.level().clip(new ClipContext(eye, end, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, CollisionContext.empty()));
			double dist = hit.getType() == HitResult.Type.MISS ? RAY_LENGTH : hit.getLocation().distanceTo(eye);
			o[19 + i] = s(dist, RAY_LENGTH);
		}

		o[35] = s(skeleton.getY() - target.getY(), 8);
		o[36 + previous.movement()] = 1.0F;
		o[41] = previous.fire();
		o[42] = s(previous.leadBin(), ActionSpace.DIMS[2] - 1);
		o[43] = b(skeleton.getTarget() == target); // not frozen in "fair": it is the skeleton's own state
		return o;
	}

	private static float s(double value, double scale) {
		return (float) Math.clamp(value / scale, -1.0, 1.0);
	}

	private static float b(boolean value) {
		return value ? 1.0F : 0.0F;
	}
}
