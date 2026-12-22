package io.github.dhruvac.rlskeletons.config;

import com.google.gson.FieldNamingPolicy;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Locale;

/**
 * Contents of {@code config/rlskeletons.json} (spec §5.1). Missing fields take the defaults below;
 * the file is rewritten on load so it always lists every option.
 */
public final class RLConfig {
	public enum Mode { TRAIN, INFER, VANILLA }

	/** train | infer | vanilla */
	public String mode = "infer";
	/** Ticks between policy decisions; the chosen action is repeated in between. */
	public int decisionInterval = 4;
	public int bridgePort = 25800;
	/** vanilla | fair | full */
	public String obsMode = "vanilla";
	public int curriculumLevel = 1;
	public String difficulty = "hard";
	public int episodeTimeoutTicks = 1200;
	public long seed = 0;
	/** Strafe input magnitude for movement tactics. Vanilla RangedBowAttackGoal uses 0.5. */
	public float strafeSpeed = 0.5F;
	/** Horizontal search distance when retreat is blocked and the skeleton pathfinds away. */
	public int retreatPathDistance = 16;
	/** Speed modifier for pathfinding moves (approach without line of sight, blocked retreat). Vanilla uses 1.0. */
	public double pathSpeed = 1.0;
	/** Infer mode policy: "network" (the trained policy) or "fixed" (always fixed_action; for hook tests). */
	public String inferPolicy = "network";
	/**
	 * Action used by the fixed policy (infer_policy "fixed"), [movement, fire, lead bin].
	 * Default: strafe left, release when drawn, lead 0.5 s.
	 */
	public int[] fixedAction = {2, 1, 2};
	/** Train/vanilla server speed: "rate" (/tick rate tick_rate) or "sprint" (/tick sprint, unbounded). */
	public String speedMode = "sprint";
	/** Tick rate for speed_mode "rate"; 10000 is the game's maximum. */
	public float tickRate = 10000.0F;
	/** How long the server tick waits for Python before logging an error and holding the last action. */
	public int bridgeTimeoutMs = 30000;
	/** Name of the Carpet fake player used as the opponent. */
	public String opponentName = "opponent";
	/** Arena interior is arena_size x arena_size blocks, centred on (0, 0). */
	public int arenaSize = 40;
	/** Barrier wall height above the floor. */
	public int arenaWallHeight = 6;
	public double spawnMinDistance = 8.0;
	/** Keep ≤ the skeleton's follow range (16) so every episode starts with a target. */
	public double spawnMaxDistance = 16.0;
	/** Minimum distance between a spawn position and the arena walls. */
	public double spawnWallMargin = 2.0;

	// Opponent controller (spec §8). Ranges are [min, max], sampled uniformly per episode.
	/** Beyond this distance the opponent chases; within it, it fights. */
	public double opponentChaseDistance = 3.0;
	/** The opponent swings only within this distance. */
	public double opponentAttackReach = 3.0;
	/** Swing once the sword's attack strength (cooldown) reaches this fraction. */
	public double opponentAttackStrength = 0.9;
	/** The shield is raised only while the skeleton is farther away than this. */
	public double opponentShieldMinDistance = 6.0;
	public double[] opponentPSwitch = {0.03, 0.15};
	public double[] opponentJumpRate = {0.0, 0.05};
	public double[] opponentShieldProb = {0.0, 0.6};
	public double[] opponentReactionTicks = {0, 6};
	/** Opponent pathfinding (cover arenas): recompute the grid path at least this often, in ticks. */
	public int opponentRepathTicks = 10;

	// Cover arenas (spec §14 M8). Ranges are [min, max] integers, sampled per episode from the episode seed.
	/**
	 * Probability that an episode gets a cover layout (else the flat arena). A reset message's
	 * "cover_prob" overrides it. At 0 the cover code draws no random numbers, so flat episodes replay
	 * exactly as before M8.
	 */
	public double coverProb = 0.0;
	/** Number of pillars (1x1 or 2x2 columns). */
	public int[] coverPillars = {8, 16};
	/** Number of straight wall segments (1 block thick, along x or z). */
	public int[] coverWalls = {5, 10};
	/** Wall segment length in blocks. */
	public int[] coverWallLength = {3, 8};
	/** Height of every cover block column; 3 blocks hides the skeleton (eye 1.74) and can't be jumped onto. */
	public int coverHeight = 3;
	/** Cover is placed at least this many blocks from the arena walls (keeps a path around the edge). */
	public int coverWallMargin = 3;
	/** Block used for cover (any solid block id). */
	public String coverBlock = "minecraft:stone_bricks";

	/** Log each skeleton's goal list whenever its weapon goal is reassessed. */
	public boolean logGoals = false;
	/** Log lead and distance for every shot. */
	public boolean logShots = false;
	/** Log every hit taken or dealt by a player (M4 fake-vs-real comparison). */
	public boolean logPlayerHits = false;
	/**
	 * Infer mode: policy network file (policy.json from trainer/export_onnx.py), relative to the game's
	 * config directory. Empty = the policy bundled in the mod jar (rlskeletons/policy.json).
	 */
	public String policyFile = "";
	/**
	 * Infer mode, evaluation only: also run the arena and bridge (needs Carpet), so trainer/evaluate.py
	 * can measure the policy network on the same seeds as training-time evaluation. Python's actions are
	 * ignored; the skeleton is driven by the policy network.
	 */
	public boolean inferArena = false;
	/** Log policy network activity (periodic batch summaries). */
	public boolean logPolicy = false;
	/** Log the opponent controller's per-episode statistics. */
	public boolean logOpponent = false;

	private static final Gson GSON = new GsonBuilder()
		.setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES)
		.setPrettyPrinting()
		.create();

	public RLConfig() {
	}

	public Mode mode() {
		return Mode.valueOf(this.mode.toUpperCase(Locale.ROOT));
	}

	public static RLConfig load(Path file) throws IOException {
		RLConfig config = new RLConfig();
		if (Files.exists(file)) {
			try (Reader reader = Files.newBufferedReader(file)) {
				RLConfig read = GSON.fromJson(reader, RLConfig.class);
				if (read != null) {
					config = read;
				}
			}
		}
		config.validate();
		Files.createDirectories(file.getParent());
		try (Writer writer = Files.newBufferedWriter(file)) {
			GSON.toJson(config, writer);
		}
		return config;
	}

	private void validate() {
		this.mode(); // throws on an unknown mode
		if (this.decisionInterval < 1) {
			throw new IllegalArgumentException("decision_interval must be >= 1");
		}
		if (!this.speedMode.equals("rate") && !this.speedMode.equals("sprint")) {
			throw new IllegalArgumentException("speed_mode must be rate or sprint, got " + this.speedMode);
		}
		if (!this.obsMode.equals("vanilla") && !this.obsMode.equals("fair")) {
			throw new IllegalArgumentException("obs_mode must be vanilla or fair (full is not implemented), got " + this.obsMode);
		}
		if (this.curriculumLevel < 1 || this.curriculumLevel > 5) {
			throw new IllegalArgumentException("curriculum_level must be 1-5, got " + this.curriculumLevel);
		}
		for (double[] range : new double[][] {this.opponentPSwitch, this.opponentJumpRate, this.opponentShieldProb, this.opponentReactionTicks}) {
			if (range == null || range.length != 2 || range[0] > range[1]) {
				throw new IllegalArgumentException("opponent parameter ranges must be [min, max]");
			}
		}
		if (!this.inferPolicy.equals("network") && !this.inferPolicy.equals("fixed")) {
			throw new IllegalArgumentException("infer_policy must be network or fixed, got " + this.inferPolicy);
		}
		if (this.coverProb < 0.0 || this.coverProb > 1.0) {
			throw new IllegalArgumentException("cover_prob must be in [0, 1], got " + this.coverProb);
		}
		for (int[] range : new int[][] {this.coverPillars, this.coverWalls, this.coverWallLength}) {
			if (range == null || range.length != 2 || range[0] < 0 || range[0] > range[1]) {
				throw new IllegalArgumentException("cover ranges must be [min, max] with 0 <= min <= max");
			}
		}
		if (this.coverHeight < 2) {
			throw new IllegalArgumentException("cover_height must be at least 2 (to block line of sight), got " + this.coverHeight);
		}
		if (this.opponentRepathTicks < 1) {
			throw new IllegalArgumentException("opponent_repath_ticks must be at least 1");
		}
		if (this.fixedAction == null || this.fixedAction.length != 3) {
			throw new IllegalArgumentException("fixed_action must have 3 entries, got " + Arrays.toString(this.fixedAction));
		}
	}
}
