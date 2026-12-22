package io.github.dhruvac.rlskeletons;

import io.github.dhruvac.rlskeletons.ai.Action;
import io.github.dhruvac.rlskeletons.ai.BridgePolicy;
import io.github.dhruvac.rlskeletons.arena.ArenaManager;
import io.github.dhruvac.rlskeletons.ai.FixedActionPolicy;
import io.github.dhruvac.rlskeletons.ai.MlpModel;
import io.github.dhruvac.rlskeletons.ai.NetworkPolicy;
import io.github.dhruvac.rlskeletons.ai.SkeletonPolicy;
import io.github.dhruvac.rlskeletons.config.RLConfig;
import io.github.dhruvac.rlskeletons.diag.PlayerHitLogger;
import io.github.dhruvac.rlskeletons.obs.MotionTracker;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.loader.api.FabricLoader;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class RLSkeletons implements ModInitializer {
	public static final String MOD_ID = "rlskeletons";
	public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

	private static final String BUNDLED_POLICY = "/rlskeletons/policy.json";

	private static RLConfig config;
	private static SkeletonPolicy policy;
	private static boolean rlGoalEnabled;
	private static boolean arenaActive;

	@Override
	public void onInitialize() {
		Path file = FabricLoader.getInstance().getConfigDir().resolve(MOD_ID + ".json");
		try {
			config = RLConfig.load(file);
		} catch (IOException e) {
			throw new UncheckedIOException("Failed to load " + file, e);
		}
		RLConfig.Mode mode = config.mode();
		BridgePolicy bridgePolicy = null;
		if (mode == RLConfig.Mode.TRAIN) {
			policy = bridgePolicy = new BridgePolicy();
		} else if (mode == RLConfig.Mode.INFER) {
			policy = config.inferPolicy.equals("fixed")
				? new FixedActionPolicy(Action.of(config.fixedAction))
				: loadNetworkPolicy(); // null if unusable: skeletons then keep vanilla AI
		}
		rlGoalEnabled = mode != RLConfig.Mode.VANILLA && policy != null;

		// Before the arena and the policy network: their end-of-tick observations read its velocities.
		MotionTracker.register();
		boolean arena = mode == RLConfig.Mode.TRAIN || mode == RLConfig.Mode.VANILLA || (mode == RLConfig.Mode.INFER && config.inferArena);
		arenaActive = arena;
		if (arena) {
			if (!FabricLoader.getInstance().isModLoaded("carpet")) {
				throw new IllegalStateException("the arena (mode " + config.mode + (mode == RLConfig.Mode.INFER ? " with infer_arena" : "")
					+ ") needs the Carpet mod: the opponent is a Carpet fake player");
			}
			try {
				new ArenaManager(config, bridgePolicy).register();
			} catch (IOException e) {
				throw new UncheckedIOException("Could not open bridge port " + config.bridgePort, e);
			}
		}
		if (policy instanceof NetworkPolicy network) {
			network.register(); // after the arena: its end-of-tick handler must run after the arena's (see NetworkPolicy)
		}
		if (config.logPlayerHits) {
			new PlayerHitLogger().register();
		}
		if (policy == null) {
			// vanilla mode (never used) or infer mode without a usable model
			policy = new FixedActionPolicy(Action.HOLD);
		}
		LOGGER.info("RL Skeletons loaded: mode={}, decision_interval={}, policy={}, rl_goal={}, arena={}",
			config.mode, config.decisionInterval, policy, rlGoalEnabled, arena);
	}

	/** Loads and checks the trained policy network; logs and returns null if it can't be used. */
	private static @Nullable NetworkPolicy loadNetworkPolicy() {
		String source = config.policyFile.isEmpty() ? "bundled " + BUNDLED_POLICY : config.policyFile;
		try {
			byte[] bytes;
			if (config.policyFile.isEmpty()) {
				try (InputStream in = RLSkeletons.class.getResourceAsStream(BUNDLED_POLICY)) {
					if (in == null) {
						throw new IOException("not found in the mod jar");
					}
					bytes = in.readAllBytes();
				}
			} else {
				bytes = Files.readAllBytes(FabricLoader.getInstance().getConfigDir().resolve(config.policyFile));
			}
			MlpModel model = new MlpModel(new String(bytes, StandardCharsets.UTF_8), config.obsMode);
			NetworkPolicy network = new NetworkPolicy(model, config);
			LOGGER.info("Loaded policy network from {} ({}, {} bytes, {} steps, checks passed)", source, model, bytes.length, model.metadata().get("timesteps"));
			return network;
		} catch (Exception e) {
			LOGGER.error("Could not load the policy network from {}; bow skeletons keep vanilla AI", source, e);
			return null;
		}
	}

	/** True when this server runs training/evaluation episodes (arena + bridge). */
	public static boolean arenaActive() {
		return arenaActive;
	}

	/** True when bow skeletons should get RLSkeletonGoal (train mode, or infer mode with a working policy). */
	public static boolean rlGoalEnabled() {
		return rlGoalEnabled;
	}

	public static RLConfig config() {
		return config;
	}

	public static SkeletonPolicy policy() {
		return policy;
	}
}
