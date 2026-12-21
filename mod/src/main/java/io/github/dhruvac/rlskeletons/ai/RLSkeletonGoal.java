package io.github.dhruvac.rlskeletons.ai;

import io.github.dhruvac.rlskeletons.RLSkeletons;
import io.github.dhruvac.rlskeletons.config.RLConfig;
import java.util.EnumSet;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.monster.skeleton.AbstractSkeleton;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.item.BowItem;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;

/**
 * Replaces vanilla RangedBowAttackGoal for bow skeletons (spec §5.2). Every decision_interval
 * ticks it asks the policy for an action and applies that action every tick in between.
 *
 * Bow handling (spec §7.2) keeps vanilla's rules: draw starts automatically once the attack
 * cooldown has elapsed and the target is visible; release needs >= 20 ticks of draw and line
 * of sight (as in vanilla); a draw is abandoned after 60 ticks without sight (as in vanilla);
 * after firing, the cooldown is vanilla's attack interval for the difficulty.
 */
public class RLSkeletonGoal extends Goal {
	public static final int FULL_DRAW_TICKS = 20;
	private static final int LOST_SIGHT_ABANDON_TICKS = 60;

	private final AbstractSkeleton mob;
	private final RLConfig config;
	private final ActionExecutor executor;
	private int attackInterval;

	private Action action = Action.HOLD;
	private int ticksUntilDecision;
	private int cooldown;
	private int ticksSinceSeen;
	private float lastShotLeadSeconds;

	public RLSkeletonGoal(AbstractSkeleton mob, RLConfig config) {
		this.mob = mob;
		this.config = config;
		this.executor = new ActionExecutor(mob, config);
		this.setFlags(EnumSet.of(Goal.Flag.MOVE, Goal.Flag.LOOK));
	}

	/** Same value vanilla gives RangedBowAttackGoal.setMinAttackInterval in reassessWeaponGoal. */
	public void setAttackInterval(int ticks) {
		this.attackInterval = ticks;
	}

	/** Ticks left before the bow can be drawn again (0 when ready). */
	public int cooldownRemaining() {
		return Math.max(0, this.cooldown);
	}

	public int attackInterval() {
		return this.attackInterval;
	}

	/** Lead used by the most recent shot (read by the arena when the arrow appears). */
	public float lastShotLeadSeconds() {
		return this.lastShotLeadSeconds;
	}

	@Override
	public boolean canUse() {
		LivingEntity target = this.mob.getTarget();
		return target != null && target.isAlive() && this.mob.isHolding(Items.BOW);
	}

	@Override
	public boolean canContinueToUse() {
		return this.canUse();
	}

	@Override
	public boolean requiresUpdateEveryTick() {
		return true;
	}

	@Override
	public void start() {
		this.mob.setAggressive(true);
		this.action = Action.HOLD;
		this.ticksUntilDecision = 0;
		this.cooldown = 0;
		this.ticksSinceSeen = 0;
		this.executor.reset();
		RLSkeletons.policy().goalStarted(this.mob);
	}

	@Override
	public void stop() {
		this.mob.setAggressive(false);
		this.mob.stopUsingItem();
		this.mob.getNavigation().stop();
		this.executor.reset();
		RLSkeletons.policy().goalStopped(this.mob);
	}

	@Override
	public void tick() {
		LivingEntity target = this.mob.getTarget();
		if (target == null) {
			return;
		}
		boolean lineOfSight = this.mob.getSensing().hasLineOfSight(target);
		this.ticksSinceSeen = lineOfSight ? 0 : this.ticksSinceSeen + 1;

		SkeletonPolicy policy = RLSkeletons.policy();
		if (policy.externallyTimed()) {
			this.action = policy.decide(this.mob, target);
		} else if (--this.ticksUntilDecision <= 0) {
			this.action = policy.decide(this.mob, target);
			this.ticksUntilDecision = this.config.decisionInterval;
		}

		this.executor.apply(this.action, target, lineOfSight);
		this.tickBow(target, lineOfSight);
	}

	private void tickBow(LivingEntity target, boolean lineOfSight) {
		if (this.mob.isUsingItem()) {
			if (!lineOfSight && this.ticksSinceSeen > LOST_SIGHT_ABANDON_TICKS) {
				this.mob.stopUsingItem();
			} else if (lineOfSight && this.action.fire() == 1 && this.mob.getTicksUsingItem() >= FULL_DRAW_TICKS) {
				this.fire(target);
			}
		} else if (--this.cooldown <= 0 && lineOfSight) {
			this.mob.startUsingItem(ProjectileUtil.getWeaponHoldingHand(this.mob, Items.BOW));
		}
	}

	private void fire(LivingEntity target) {
		int pullTime = this.mob.getTicksUsingItem();
		this.mob.stopUsingItem();
		// Target velocity from the last tick's movement, which works for any entity (a server-side
		// player's deltaMovement is not its real motion).
		Vec3 velocity = new Vec3(target.getX() - target.xo, target.getY() - target.yo, target.getZ() - target.zo);
		float leadTicks = this.action.leadSeconds() * 20.0F;
		RLSkeletonAccess aim = (RLSkeletonAccess) this.mob;
		this.lastShotLeadSeconds = this.action.leadSeconds(); // set before the arrow spawns (the arena reads it then)
		aim.rlskeletons$setAimOffset(velocity.scale(leadTicks));
		try {
			this.mob.performRangedAttack(target, BowItem.getPowerForTime(pullTime));
		} finally {
			aim.rlskeletons$setAimOffset(null);
		}
		this.cooldown = this.attackInterval;
		if (this.config.logShots) {
			RLSkeletons.LOGGER.info("shot: skeleton={} lead={}s distance={} target_velocity={}",
				this.mob.getId(), this.action.leadSeconds(), String.format("%.2f", this.mob.distanceTo(target)), velocity);
		}
	}
}
