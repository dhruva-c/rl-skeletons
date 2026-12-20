package io.github.dhruvac.rlskeletons;

/**
 * Constants shared with the Python trainer (trainer/protocol.py). Bump PROTOCOL_VERSION whenever the
 * message format, observation layout or action space changes; both sides refuse a mismatch.
 */
public final class Protocol {
	public static final int PROTOCOL_VERSION = 1;
	public static final int OBS_DIM = 43;
	public static final int[] ACTION_DIMS = {5, 2, 6};

	private Protocol() {
	}
}
