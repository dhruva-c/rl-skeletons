package io.github.dhruvac.rlskeletons.obs;

import java.util.Iterator;
import java.util.Map;
import java.util.WeakHashMap;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

/**
 * Target velocity, measured as the change in position between the ends of the last two server ticks.
 *
 * Why not {@code x - xo}: for a real (client-controlled) player the server resets xo to the current
 * position whenever it applies the client's movement (ServerGamePacketListenerImpl: handleMovePlayer,
 * tickPlayer), so {@code x - xo} reads ~0 whenever another system looks at it, and the skeleton saw a
 * strafing player as standing still. Carpet fake players (the training opponent) and mobs move inside
 * their own tick, so for them {@code x - xo} was right, and this tracker gives the same numbers.
 * {@code getDeltaMovement()} isn't an option either: a server-side player's deltaMovement isn't its
 * real motion.
 *
 * Two readings: {@link #velocity} (last full tick, for observations built at the end of a tick) and
 * {@link #velocitySinceLastTick} (for the shot, mid-tick). Both match the old {@code x - xo} values for
 * the fake-player opponent exactly (checked: 5,000 evaluation episodes replay identically).
 *
 * An entity is tracked from the first time its velocity is asked for (velocity 0 until the next end of
 * tick), and dropped when it's removed or nobody asked for MAX_IDLE_TICKS. The update runs on
 * END_SERVER_TICK and must be registered before any handler that builds observations (RLSkeletons).
 */
public final class MotionTracker {
	private static final int MAX_IDLE_TICKS = 200;

	private static final class Entry {
		Vec3 last;
		Vec3 velocity = Vec3.ZERO;
		int idle;

		Entry(Vec3 pos) {
			this.last = pos;
		}
	}

	private static final Map<Entity, Entry> TRACKED = new WeakHashMap<>();

	private MotionTracker() {
	}

	public static void register() {
		ServerTickEvents.END_SERVER_TICK.register(server -> update());
	}

	private static void update() {
		for (Iterator<Map.Entry<Entity, Entry>> it = TRACKED.entrySet().iterator(); it.hasNext(); ) {
			Map.Entry<Entity, Entry> e = it.next();
			Entity entity = e.getKey();
			Entry entry = e.getValue();
			if (entity.isRemoved() || ++entry.idle > MAX_IDLE_TICKS) {
				it.remove();
				continue;
			}
			Vec3 pos = entity.position();
			entry.velocity = pos.subtract(entry.last);
			entry.last = pos;
		}
	}

	/** Blocks per tick over the last full server tick. */
	public static Vec3 velocity(Entity entity) {
		Entry entry = TRACKED.computeIfAbsent(entity, e -> new Entry(e.position()));
		entry.idle = 0;
		return entry.velocity;
	}

	/**
	 * Movement since the end of the last server tick, for use in the middle of a tick (the skeleton's
	 * shot). By then the target has usually already moved this tick (a client's movement packets are
	 * applied before entities tick; the fake player moves in its own tick, before the skeleton's), so
	 * this is the latest tick's movement; it's what {@code x - xo} gave for the training opponent.
	 */
	public static Vec3 velocitySinceLastTick(Entity entity) {
		Entry entry = TRACKED.computeIfAbsent(entity, e -> new Entry(e.position()));
		entry.idle = 0;
		return entity.position().subtract(entry.last);
	}

	/** After a teleport (arena reset): velocity 0 from here, as if the entity had been standing there. */
	public static void reset(Entity entity) {
		Entry entry = new Entry(entity.position());
		TRACKED.put(entity, entry);
	}
}
