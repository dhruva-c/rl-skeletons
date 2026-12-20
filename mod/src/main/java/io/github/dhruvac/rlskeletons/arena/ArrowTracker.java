package io.github.dhruvac.rlskeletons.arena;

import io.github.dhruvac.rlskeletons.mixin.AbstractArrowAccessor;
import java.util.Iterator;
import java.util.Map;
import java.util.WeakHashMap;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;

/**
 * Follows each arrow the arena skeleton fires until it resolves (spec §5.2):
 * hit = it damaged the opponent; miss = it stuck in a block or disappeared without damaging the
 * opponent. An arrow the shield blocks bounces off and later lands, so it ends as a miss (and is
 * also counted in arrows_blocked). Arrows still flying when the episode ends are not counted.
 */
final class ArrowTracker {
	private final Map<AbstractArrow, Boolean> live = new WeakHashMap<>();
	private final EpisodeEvents events;

	ArrowTracker(EpisodeEvents events) {
		this.events = events;
	}

	void fired(AbstractArrow arrow) {
		this.live.put(arrow, Boolean.TRUE);
		this.events.arrowsFired++;
	}

	boolean isTracked(AbstractArrow arrow) {
		return this.live.containsKey(arrow);
	}

	void hit(AbstractArrow arrow) {
		if (this.live.remove(arrow) != null) {
			this.events.arrowsHit++;
		}
	}

	/** Call once per tick, after entities have moved. */
	void tick() {
		for (Iterator<AbstractArrow> it = this.live.keySet().iterator(); it.hasNext(); ) {
			AbstractArrow arrow = it.next();
			if (arrow.isRemoved() || ((AbstractArrowAccessor) arrow).rlskeletons$isInGround()) {
				it.remove();
				this.events.arrowsMissed++;
			}
		}
	}

	void clear() {
		this.live.clear();
	}
}
