package io.github.dhruvac.rlskeletons.arena;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import io.github.dhruvac.rlskeletons.config.RLConfig;
import java.util.ArrayDeque;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.monster.skeleton.AbstractSkeleton;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Scripted opponent (spec §8): a state machine ticked every server tick that presses the fake
 * player's keys. Chase (beyond chase distance): face the skeleton, walk/sprint forward, Markov
 * strafing, random jumps. Attack (within reach): keep strafing, swing when the sword is charged.
 * Shield: raised while the skeleton draws its bow beyond the shield distance, decided once per draw.
 * The controller reacts to what it saw {@code reaction_ticks} ago. All randomness comes from one
 * RNG seeded from the episode seed.
 *
 * In a cover arena (M8), when cover blocks the straight line to the skeleton, the chase follows a grid
 * path around it instead (CoverLayout.path, recomputed every opponent_repath_ticks): face the farthest
 * waypoint it can walk to in a straight line and move forward, no strafing. A fake player has no mob
 * pathfinder, so this is the opponent's own simple one. Without cover the controller behaves exactly
 * as before (same RNG draws, same inputs).
 */
final class OpponentController {
	/** Per-episode behaviour parameters. Disabled behaviours (by curriculum level) are zeroed. */
	record Params(int level, double pSwitch, double jumpRate, double shieldProb, boolean sprint, int reactionTicks) {
		/** Level 1–4 as in spec §8; level 5 picks one of 1–4 per episode. */
		static Params sample(int curriculumLevel, RandomSource rng, RLConfig c) {
			int level = curriculumLevel == 5 ? 1 + rng.nextInt(4) : curriculumLevel;
			// always draw every parameter so the RNG stream doesn't depend on the level
			double pSwitch = Mth.lerp(rng.nextDouble(), c.opponentPSwitch[0], c.opponentPSwitch[1]);
			double jumpRate = Mth.lerp(rng.nextDouble(), c.opponentJumpRate[0], c.opponentJumpRate[1]);
			double shieldProb = Mth.lerp(rng.nextDouble(), c.opponentShieldProb[0], c.opponentShieldProb[1]);
			boolean sprint = rng.nextBoolean();
			int lo = (int) c.opponentReactionTicks[0], hi = (int) c.opponentReactionTicks[1];
			int reaction = lo + rng.nextInt(hi - lo + 1);
			return switch (level) {
				case 1 -> new Params(1, 0.0, 0.0, 0.0, false, 0);           // stands still
				case 2 -> new Params(2, 0.0, 0.0, 0.0, false, reaction);    // walks straight at it
				case 3 -> new Params(3, pSwitch, 0.0, 0.0, sprint, reaction); // chase + Markov strafing
				case 4 -> new Params(4, pSwitch, jumpRate, shieldProb, sprint, reaction); // full
				default -> throw new IllegalArgumentException("curriculum level " + curriculumLevel);
			};
		}

		JsonObject toJson() {
			JsonObject o = new JsonObject();
			o.addProperty("level", this.level);
			o.addProperty("p_switch", round(this.pSwitch));
			o.addProperty("jump_rate", round(this.jumpRate));
			o.addProperty("shield_prob", round(this.shieldProb));
			o.addProperty("sprint", this.sprint);
			o.addProperty("reaction_ticks", this.reactionTicks);
			return o;
		}
	}

	/** What the opponent saw of the skeleton on one tick. */
	private record Seen(Vec3 aim, Vec3 pos, boolean drawing) {
	}

	private final Params params;
	private final RandomSource rng;
	private final OpponentInput input;
	private final RLConfig config;
	private final @Nullable CoverLayout cover;
	private java.util.List<Vec3> path = java.util.List.of();
	private int repathIn;
	private final ArrayDeque<Seen> seen = new ArrayDeque<>();
	private float strafeDir;
	private boolean lastSeenDrawing;
	private boolean shieldThisDraw;
	private boolean actualDrawing;
	private int actualDrawStart = -1;
	private boolean shieldUp;

	// per-episode statistics (spec §14 M4 check: "each level behaves as specified")
	private int ticks, chaseTicks, attackTicks, shieldTicks, sprintTicks, strafeTicks;
	private int strafeSwitches, jumps, swings, shieldRaises, draws, pathTicks;
	private final JsonArray shieldLatency = new JsonArray();
	private double walked;
	private @Nullable Vec3 lastPos;

	OpponentController(Params params, RandomSource rng, OpponentInput input, RLConfig config, @Nullable CoverLayout cover) {
		this.params = params;
		this.rng = rng;
		this.input = input;
		this.config = config;
		this.cover = cover;
		this.strafeDir = rng.nextBoolean() ? 1.0F : -1.0F;
		input.stop();
	}

	Params params() {
		return this.params;
	}

	void tick(ServerPlayer self, AbstractSkeleton skeleton) {
		this.ticks++;
		Vec3 pos = self.position();
		if (this.lastPos != null) {
			this.walked += Math.sqrt(Mth.square(pos.x - this.lastPos.x) + Mth.square(pos.z - this.lastPos.z));
		}
		this.lastPos = pos;
		boolean drawingNow = skeleton.isUsingItem();
		if (drawingNow && !this.actualDrawing) {
			this.actualDrawStart = this.ticks;
			this.draws++;
		}
		this.actualDrawing = drawingNow;

		// Reaction delay: decide from what was seen reaction_ticks ago.
		this.seen.addLast(new Seen(skeleton.getBoundingBox().getCenter(), skeleton.position(), drawingNow));
		while (this.seen.size() > this.params.reactionTicks + 1) {
			this.seen.removeFirst();
		}
		Seen s = this.seen.peekFirst();

		if (this.params.level == 1) {
			this.input.move(0.0F, 0.0F, false);
			return;
		}
		this.input.lookAt(s.aim);
		double dist = self.position().distanceTo(s.pos);

		// Markov strafing: switch direction with probability p_switch every tick.
		if (this.params.pSwitch > 0.0 && this.rng.nextDouble() < this.params.pSwitch) {
			this.strafeDir = -this.strafeDir;
			this.strafeSwitches++;
		}
		float strafe = this.params.pSwitch > 0.0 ? this.strafeDir : 0.0F;

		// Shield: one roll per (seen) draw; up while the draw lasts and the skeleton is far enough away.
		if (s.drawing && !this.lastSeenDrawing) {
			this.shieldThisDraw = this.params.shieldProb > 0.0 && this.rng.nextDouble() < this.params.shieldProb;
		}
		this.lastSeenDrawing = s.drawing;
		boolean shield = s.drawing && this.shieldThisDraw && dist > this.config.opponentShieldMinDistance;
		if (shield && !this.shieldUp) {
			this.shieldRaises++;
			this.shieldLatency.add(this.actualDrawing ? this.ticks - this.actualDrawStart : -1);
		}
		this.shieldUp = shield;
		this.input.setUsing(shield);
		if (shield) {
			this.shieldTicks++;
		}

		if (dist > this.config.opponentChaseDistance && this.cover != null && !this.cover.canWalk(self.position(), s.pos)) {
			this.chaseTicks++;
			this.pathTicks++;
			this.followPath(self, s.pos, this.params.sprint && !shield);
		} else if (dist > this.config.opponentChaseDistance) {
			this.chaseTicks++;
			boolean sprint = this.params.sprint && !shield;
			this.input.move(1.0F, strafe, sprint);
			if (sprint) {
				this.sprintTicks++;
			}
			if (this.params.jumpRate > 0.0 && self.onGround() && this.rng.nextDouble() < this.params.jumpRate) {
				this.input.jump();
				this.jumps++;
			}
		} else {
			this.attackTicks++;
			this.input.move(0.0F, strafe, false);
			if (!shield && dist <= this.config.opponentAttackReach && self.getAttackStrengthScale(0.5F) >= this.config.opponentAttackStrength) {
				this.input.attack();
				this.swings++;
			}
		}
		if (strafe != 0.0F) {
			this.strafeTicks++;
		}
	}

	/** Walks toward the farthest path waypoint reachable in a straight line. */
	private void followPath(ServerPlayer self, Vec3 goal, boolean sprint) {
		if (--this.repathIn <= 0 || this.path.isEmpty()) {
			this.path = this.cover.path(self.position(), goal, self.getY());
			this.repathIn = this.config.opponentRepathTicks;
		}
		Vec3 pos = self.position();
		while (this.path.size() > 1 && Mth.square(this.path.getFirst().x - pos.x) + Mth.square(this.path.getFirst().z - pos.z) < 0.09) {
			this.path = this.path.subList(1, this.path.size()); // standing on it already
		}
		if (this.path.isEmpty()) {
			this.input.move(0.0F, 0.0F, false); // no path (shouldn't happen: spawns are in one open region)
			return;
		}
		int next = 0; // if none is straight-line reachable (brushing a corner), head for the first waypoint
		for (int i = this.path.size() - 1; i > 0; i--) {
			if (this.cover.canWalk(pos, this.path.get(i))) {
				next = i;
				break;
			}
		}
		this.path = this.path.subList(next, this.path.size());
		Vec3 waypoint = this.path.getFirst();
		this.input.lookAt(new Vec3(waypoint.x, self.getEyeY(), waypoint.z));
		this.input.move(1.0F, 0.0F, sprint);
		if (sprint) {
			this.sprintTicks++;
		}
	}

	void stop() {
		this.input.stop();
	}

	JsonObject stats() {
		JsonObject o = this.params.toJson();
		o.addProperty("ticks", this.ticks);
		o.addProperty("chase_ticks", this.chaseTicks);
		o.addProperty("attack_ticks", this.attackTicks);
		o.addProperty("sprint_ticks", this.sprintTicks);
		o.addProperty("strafe_ticks", this.strafeTicks);
		o.addProperty("strafe_switches", this.strafeSwitches);
		o.addProperty("jumps", this.jumps);
		o.addProperty("swings", this.swings);
		o.addProperty("skeleton_draws", this.draws);
		o.addProperty("shield_raises", this.shieldRaises);
		o.addProperty("shield_ticks", this.shieldTicks);
		o.add("shield_latency", this.shieldLatency);
		o.addProperty("walked", round(this.walked));
		o.addProperty("path_ticks", this.pathTicks);
		return o;
	}

	private static double round(double v) {
		return Math.round(v * 10000.0) / 10000.0;
	}
}
