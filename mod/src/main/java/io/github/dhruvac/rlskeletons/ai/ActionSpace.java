package io.github.dhruvac.rlskeletons.ai;

/** Action space shared with the Python trainer: MultiDiscrete([5, 2, 6]) (spec §7). */
public final class ActionSpace {
	public static final int[] DIMS = io.github.dhruvac.rlskeletons.Protocol.ACTION_DIMS;

	public static final int APPROACH = 0;
	public static final int RETREAT = 1;
	public static final int STRAFE_LEFT = 2;
	public static final int STRAFE_RIGHT = 3;
	public static final int HOLD = 4;

	/** Lead-time bins in seconds (spec §7.3). */
	public static final float[] LEAD_SECONDS = {0.0F, 0.25F, 0.5F, 0.75F, 1.0F, 1.5F};

	private ActionSpace() {
	}
}
