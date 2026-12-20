package io.github.dhruvac.rlskeletons;

import net.fabricmc.api.ModInitializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class RLSkeletons implements ModInitializer {
	public static final String MOD_ID = "rlskeletons";
	public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

	@Override
	public void onInitialize() {
		LOGGER.info("RL Skeletons loaded");
	}
}
