package io.github.dhruvac.rlskeletons.ai;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.skeleton.AbstractSkeleton;

/**
 * Train mode: actions are set by the arena (which gets them from Python over the bridge) and read by
 * the goal every tick. The arena owns decision timing, so the goal does not keep its own clock.
 */
public final class BridgePolicy implements SkeletonPolicy {
	private final Map<UUID, Action> actions = new ConcurrentHashMap<>();

	public void set(AbstractSkeleton skeleton, Action action) {
		this.actions.put(skeleton.getUUID(), action);
	}

	public void clear(AbstractSkeleton skeleton) {
		this.actions.remove(skeleton.getUUID());
	}

	@Override
	public Action decide(AbstractSkeleton skeleton, LivingEntity target) {
		return this.actions.getOrDefault(skeleton.getUUID(), Action.HOLD);
	}

	@Override
	public boolean externallyTimed() {
		return true;
	}
}
