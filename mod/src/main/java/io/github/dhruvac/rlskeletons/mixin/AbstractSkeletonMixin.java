package io.github.dhruvac.rlskeletons.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import io.github.dhruvac.rlskeletons.RLSkeletons;
import io.github.dhruvac.rlskeletons.ai.RLSkeletonAccess;
import io.github.dhruvac.rlskeletons.ai.RLSkeletonGoal;
import io.github.dhruvac.rlskeletons.config.RLConfig;
import java.util.stream.Collectors;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.goal.MeleeAttackGoal;
import net.minecraft.world.entity.ai.goal.RangedBowAttackGoal;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.monster.skeleton.AbstractSkeleton;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(AbstractSkeleton.class)
public abstract class AbstractSkeletonMixin extends Monster implements RLSkeletonAccess {
	@Shadow
	@Final
	private RangedBowAttackGoal<AbstractSkeleton> bowGoal;

	@Shadow
	@Final
	private MeleeAttackGoal meleeGoal;

	@Shadow
	protected abstract int getHardAttackInterval();

	@Shadow
	protected abstract int getAttackInterval();

	@Unique
	private @Nullable RLSkeletonGoal rlskeletons$goal;

	@Unique
	private @Nullable Vec3 rlskeletons$aimOffset;

	protected AbstractSkeletonMixin(EntityType<? extends Monster> type, Level level) {
		super(type, level);
	}

	/**
	 * Mirrors vanilla reassessWeaponGoal, but adds RLSkeletonGoal instead of the vanilla bow goal
	 * (spec §5.2). Vanilla re-runs this on construction, NBT load and equipment change, so replacing
	 * it here (rather than swapping goals once) keeps the vanilla bow goal from ever coming back.
	 */
	@Inject(method = "reassessWeaponGoal", at = @At("HEAD"), cancellable = true)
	private void rlskeletons$reassessWeaponGoal(CallbackInfo ci) {
		RLConfig config = RLSkeletons.config();
		if (!RLSkeletons.rlGoalEnabled() || this.level() == null || this.level().isClientSide()) {
			return; // vanilla behaviour (vanilla mode, or infer mode without a usable policy)
		}
		AbstractSkeleton self = (AbstractSkeleton) (Object) this;
		this.goalSelector.removeGoal(this.meleeGoal);
		this.goalSelector.removeGoal(this.bowGoal);
		if (this.rlskeletons$goal != null) {
			this.goalSelector.removeGoal(this.rlskeletons$goal);
		}

		if (this.getItemInHand(ProjectileUtil.getWeaponHoldingHand(self, Items.BOW)).is(Items.BOW)) {
			if (this.rlskeletons$goal == null) {
				this.rlskeletons$goal = new RLSkeletonGoal(self, config);
			}
			int interval = this.level().getDifficulty() == Difficulty.HARD ? this.getHardAttackInterval() : this.getAttackInterval();
			this.rlskeletons$goal.setAttackInterval(interval);
			this.goalSelector.addGoal(4, this.rlskeletons$goal);
		} else {
			this.goalSelector.addGoal(4, this.meleeGoal);
		}

		if (config.logGoals) {
			RLSkeletons.LOGGER.info("goals for {} #{}: {}", self.getType().toShortString(), self.getId(),
				this.goalSelector.getAvailableGoals().stream()
					.map(g -> g.getPriority() + ":" + rlskeletons$goalName(g.getGoal().getClass()))
					.collect(Collectors.joining(", ")));
		}
		ci.cancel();
	}

	/** Anonymous goals (vanilla's melee goal is an anonymous MeleeAttackGoal) are named by their superclass. */
	@Unique
	private static String rlskeletons$goalName(Class<?> type) {
		return type.isAnonymousClass() ? type.getSuperclass().getSimpleName() : type.getSimpleName();
	}

	@Override
	public @Nullable RLSkeletonGoal rlskeletons$goal() {
		RLSkeletonGoal goal = this.rlskeletons$goal;
		return goal != null && this.goalSelector.getAvailableGoals().stream().anyMatch(g -> g.getGoal() == goal) ? goal : null;
	}

	@Override
	public void rlskeletons$setAimOffset(@Nullable Vec3 offset) {
		this.rlskeletons$aimOffset = offset;
	}

	// Lead-time aim (spec §7.3): shift only the target position read by vanilla performRangedAttack.
	// Gravity correction, speed 1.6 and difficulty inaccuracy stay vanilla. These three calls are the
	// only LivingEntity.getX/getY(D)/getZ calls in the method (the skeleton's own use AbstractSkeleton).

	@WrapOperation(method = "performRangedAttack", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/LivingEntity;getX()D"))
	private double rlskeletons$leadX(LivingEntity target, Operation<Double> original) {
		double x = original.call(target);
		return this.rlskeletons$aimOffset == null ? x : x + this.rlskeletons$aimOffset.x;
	}

	@WrapOperation(method = "performRangedAttack", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/LivingEntity;getY(D)D"))
	private double rlskeletons$leadY(LivingEntity target, double fraction, Operation<Double> original) {
		double y = original.call(target, fraction);
		return this.rlskeletons$aimOffset == null ? y : y + this.rlskeletons$aimOffset.y;
	}

	@WrapOperation(method = "performRangedAttack", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/LivingEntity;getZ()D"))
	private double rlskeletons$leadZ(LivingEntity target, Operation<Double> original) {
		double z = original.call(target);
		return this.rlskeletons$aimOffset == null ? z : z + this.rlskeletons$aimOffset.z;
	}
}
