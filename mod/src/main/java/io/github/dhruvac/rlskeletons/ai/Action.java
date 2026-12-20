package io.github.dhruvac.rlskeletons.ai;

/** One decision: movement tactic, fire (1 = release if fully drawn), lead bin. */
public record Action(int movement, int fire, int leadBin) {
	public static final Action HOLD = new Action(ActionSpace.HOLD, 0, 0);

	public Action {
		check(movement, 0);
		check(fire, 1);
		check(leadBin, 2);
	}

	public static Action of(int[] a) {
		return new Action(a[0], a[1], a[2]);
	}

	public float leadSeconds() {
		return ActionSpace.LEAD_SECONDS[this.leadBin];
	}

	private static void check(int value, int head) {
		if (value < 0 || value >= ActionSpace.DIMS[head]) {
			throw new IllegalArgumentException("action head " + head + " out of range: " + value);
		}
	}
}
