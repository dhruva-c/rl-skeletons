package io.github.dhruvac.rlskeletons.ai;

import io.github.dhruvac.rlskeletons.RLSkeletons;
import io.github.dhruvac.rlskeletons.config.RLConfig;
import io.github.dhruvac.rlskeletons.obs.ObservationBuilder;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.skeleton.AbstractSkeleton;

/**
 * Infer mode (spec §5.2): every RL skeleton's actions come from the bundled trained actor
 * (policy.json, evaluated by MlpModel in plain Java), no Python.
 *
 * Timing copies training exactly. In training the arena builds the observation at the end of a server
 * tick (after the opponent controller has acted), every decision_interval ticks counted from the
 * episode's first tick, and the chosen action is applied from the next tick on. Here, at the end of
 * each server tick (this handler is registered after the arena's), every tracked skeleton that is due
 * and has a target gets an observation; all of them go through the network in one batch, and the goals
 * read their new action from the next tick. "Ticks since target last seen" and "previous action" are
 * tracked the same way the arena tracks them.
 *
 * A skeleton is tracked from the first time its goal starts (or, in the arena, from its spawn tick)
 * until it is removed or dies. Its decision clock, last action and line-of-sight counter carry over
 * when it loses and regains a target, as they do in a training episode.
 */
public final class NetworkPolicy implements SkeletonPolicy {
	private static final class Tracked {
		final AbstractSkeleton mob;
		final ObservationBuilder observations;
		Action action = Action.HOLD;
		int ticks;
		int ticksSinceSeen = -1; // the first observation reports 0, as at an arena reset

		Tracked(AbstractSkeleton mob, String obsMode) {
			this.mob = mob;
			this.observations = new ObservationBuilder(obsMode);
		}
	}

	private final MlpModel model;
	private final RLConfig config;
	private final Map<AbstractSkeleton, Tracked> tracked = new IdentityHashMap<>();
	private long decisions;
	private long batches;

	public NetworkPolicy(MlpModel model, RLConfig config) {
		this.model = model;
		this.config = config;
	}

	public void register() {
		ServerTickEvents.END_SERVER_TICK.register(this::onEndTick);
		ServerLifecycleEvents.SERVER_STOPPED.register(s -> {
			if (this.config.logPolicy) {
				RLSkeletons.LOGGER.info("Policy network: {} decisions in {} batches", this.decisions, this.batches);
			}
			this.tracked.clear();
		});
	}

	@Override
	public Action decide(AbstractSkeleton skeleton, LivingEntity target) {
		Tracked t = this.tracked.get(skeleton);
		return t == null ? Action.HOLD : t.action;
	}

	@Override
	public boolean externallyTimed() {
		return true;
	}

	@Override
	public void goalStarted(AbstractSkeleton skeleton) {
		this.tracked.computeIfAbsent(skeleton, s -> new Tracked(s, this.config.obsMode));
	}

	@Override
	public void episodeStarted(AbstractSkeleton skeleton) {
		this.tracked.put(skeleton, new Tracked(skeleton, this.config.obsMode));
	}

	private void onEndTick(MinecraftServer server) {
		if (this.tracked.isEmpty()) {
			return;
		}
		List<Tracked> batch = new ArrayList<>();
		List<float[]> obs = new ArrayList<>();
		for (Iterator<Tracked> it = this.tracked.values().iterator(); it.hasNext(); ) {
			Tracked t = it.next();
			AbstractSkeleton mob = t.mob;
			if (mob.isRemoved() || !mob.isAlive()) { // unloaded or dead without the goal being stopped
				it.remove();
				continue;
			}
			boolean due = t.ticks++ % this.config.decisionInterval == 0;
			LivingEntity target = mob.getTarget();
			if (target == null) {
				continue; // nothing to observe; the goal isn't running
			}
			boolean los = mob.getSensing().hasLineOfSight(target);
			t.ticksSinceSeen = los ? 0 : t.ticksSinceSeen + 1;
			if (!due) {
				continue;
			}
			batch.add(t);
			obs.add(t.observations.build(mob, target, los, t.ticksSinceSeen, t.action));
		}
		if (batch.isEmpty()) {
			return;
		}
		Action[] actions;
		try {
			actions = this.model.act(obs.toArray(new float[0][]));
		} catch (RuntimeException e) {
			RLSkeletons.LOGGER.error("Policy network failed; skeletons hold their last action this tick", e);
			return;
		}
		for (int i = 0; i < actions.length; i++) {
			batch.get(i).action = actions[i];
		}
		this.decisions += actions.length;
		this.batches++;
		if (this.config.logPolicy && this.batches % 200 == 1) {
			RLSkeletons.LOGGER.info("Policy network: batch of {} (tracked {}), e.g. skeleton #{} -> {}; {} decisions so far",
				actions.length, this.tracked.size(), batch.getFirst().mob.getId(), actions[0], this.decisions);
		}
	}

	@Override
	public String toString() {
		return "NetworkPolicy[" + this.model + ", " + this.model.metadata().get("source_model") + " @ " + this.model.metadata().get("timesteps") + " steps]";
	}
}
