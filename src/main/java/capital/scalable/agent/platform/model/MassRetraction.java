package capital.scalable.agent.platform.model;

/** Whether a window replace would delete more than the broker plausibly retracted. */
public final class MassRetraction {

	private MassRetraction() {
	}

	/** A real retraction is one record, rarely two; a fetch that lost pages takes many. */
	public static boolean isSuspect(int stale, int cached) {
		return stale > Math.max(1, cached / 2);
	}
}
