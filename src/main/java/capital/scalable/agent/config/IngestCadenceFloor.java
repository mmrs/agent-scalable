package capital.scalable.agent.config;

import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/**
 * The fastest each ingest may be scheduled. The floors are protected yaml; this refuses a cadence
 * below one, naming both keys, so the console that sets a cadence cannot outrun the broker.
 */
public final class IngestCadenceFloor {

	public static final String SNAPSHOT_CRON = "agent.ingest.snapshot.cron";

	public static final String TRANSACTIONS_CRON = "agent.ingest.transactions.cron";

	public static final String SESSION_CRON = "agent.ingest.session.cron";

	/** Cadence key → the protected key holding the least gap between its firings. */
	static final Map<String, String> FLOORS = Map.of(
			SNAPSHOT_CRON, "agent.ingest-floor.snapshot",
			TRANSACTIONS_CRON, "agent.ingest-floor.transactions",
			SESSION_CRON, "agent.ingest-floor.session");

	private IngestCadenceFloor() {
	}

	/**
	 * @param cron the value of a cadence key, null where there is none
	 * @param floor the value of a floor key, null where there is none
	 * @throws IllegalArgumentException naming the cadence key and the floor it breaks
	 */
	public static void check(Function<String, String> cron, Function<String, Duration> floor) {
		FLOORS.forEach((cadenceKey, floorKey) -> {
			Duration least = floor.apply(floorKey);
			Duration shortest = CronCadence.shortest(cron.apply(cadenceKey));
			if (Objects.nonNull(least) && Objects.nonNull(shortest) && shortest.compareTo(least) < 0) {
				throw new IllegalArgumentException(cadenceKey + " fires every " + shortest.toSeconds()
						+ "s at its closest, below the floor of " + least.toSeconds() + "s ("
						+ floorKey + "), which the console cannot lower");
			}
		});
	}
}
