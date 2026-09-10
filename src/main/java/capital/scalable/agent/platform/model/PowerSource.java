package capital.scalable.agent.platform.model;

/** Where the host is drawing power from, as the operating system reports it. */
public enum PowerSource {

	MAINS,

	BATTERY,

	/**
	 * No reading at all — no known power interface, or one that refused. Its own case rather than
	 * folding into {@link #MAINS}: "nothing is wrong" and "nobody looked" are what an absent
	 * alert is ambiguous between, and the watcher treats them differently.
	 */
	UNKNOWN
}
