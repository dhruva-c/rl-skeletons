package io.github.dhruvac.rlskeletons.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import io.github.dhruvac.rlskeletons.RLSkeletons;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.skeleton.AbstractSkeleton;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(ProjectileUtil.class)
public abstract class ProjectileUtilMixin {
	/**
	 * Only while the arena runs (train, vanilla, or infer with infer_arena): seed a skeleton arrow's own RNG from the skeleton's (seeded) RNG right before
	 * its first use. The arrow RNG draws base damage, inaccuracy spread and the crit bonus, so this
	 * makes a whole episode reproducible from its seed. The distributions are unchanged.
	 */
	@WrapOperation(method = "getMobArrow", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/entity/projectile/arrow/AbstractArrow;setBaseDamageFromMob(F)V"))
	private static void rlskeletons$seedArrow(AbstractArrow arrow, float power, Operation<Void> original,
			@Local(argsOnly = true) LivingEntity mob) {
		if (mob instanceof AbstractSkeleton && RLSkeletons.arenaActive()) {
			arrow.getRandom().setSeed(mob.getRandom().nextLong());
		}
		original.call(arrow, power);
	}
}
