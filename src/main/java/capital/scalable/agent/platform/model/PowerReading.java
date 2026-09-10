package capital.scalable.agent.platform.model;

/**
 * One observation of the host's power state.
 *
 * @param battery charge percentage, or null when the host has no battery or would not say
 */
public record PowerReading(PowerSource source, Integer battery) {

	public static PowerReading unknown() {
		return new PowerReading(PowerSource.UNKNOWN, null);
	}

	public boolean isOnMains() {
		return this.source == PowerSource.MAINS;
	}
}
