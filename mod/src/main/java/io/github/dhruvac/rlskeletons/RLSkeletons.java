package io.github.dhruvac.rlskeletons;

import io.github.dhruvac.rlskeletons.ai.Action;
import io.github.dhruvac.rlskeletons.ai.BridgePolicy;
import io.github.dhruvac.rlskeletons.arena.ArenaManager;
import io.github.dhruvac.rlskeletons.ai.FixedActionPolicy;
import io.github.dhruvac.rlskeletons.ai.SkeletonPolicy;
import io.github.dhruvac.rlskeletons.config.RLConfig;
import io.github.dhruvac.rlskeletons.diag.PlayerHitLogger;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class RLSkeletons implements ModInitializer {
	public static final String MOD_ID = "rlskeletons";
	public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

	private static RLConfig config;
	private static SkeletonPolicy policy;

	@Override
	public void onInitialize() {
		Path file = FabricLoader.getInstance().getConfigDir().resolve(MOD_ID + ".json");
		try {
			config = RLConfig.load(file);
		} catch (IOException e) {
			throw new UncheckedIOException("Failed to load " + file, e);
		}
		RLConfig.Mode mode = config.mode();
		if (mode == RLConfig.Mode.TRAIN || mode == RLConfig.Mode.VANILLA) {
			if (!FabricLoader.getInstance().isModLoaded("carpet")) {
				throw new IllegalStateException("mode " + config.mode + " needs the Carpet mod (the opponent is a Carpet fake player)");
			}
			BridgePolicy bridgePolicy = mode == RLConfig.Mode.TRAIN ? new BridgePolicy() : null;
			policy = bridgePolicy;
			try {
				new ArenaManager(config, bridgePolicy).register();
			} catch (IOException e) {
				throw new UncheckedIOException("Could not open bridge port " + config.bridgePort, e);
			}
		}
		if (config.logPlayerHits) {
			new PlayerHitLogger().register();
		}
		if (policy == null) {
			// infer (and vanilla, where it is never used): fixed policy until the ONNX policy (M7) exists.
			policy = new FixedActionPolicy(Action.of(config.fixedAction));
		}
		LOGGER.info("RL Skeletons loaded: mode={}, decision_interval={}, policy={}", config.mode, config.decisionInterval, policy);
	}

	public static RLConfig config() {
		return config;
	}

	public static SkeletonPolicy policy() {
		return policy;
	}
}
