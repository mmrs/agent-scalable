package capital.scalable.agent.engine.service;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.springframework.stereotype.Service;

/**
 * The highest and lowest price each instrument has reached since tracking began.
 *
 * <p>Runs every cycle whether or not anything alerts, so the record stays accurate through quiet
 * days too — a high set on a day nothing crossed a threshold is still a high.
 *
 * <p>It <b>never causes an alert</b>. A new high is not a reason to say something; it only
 * decorates a message already being sent for another reason. Making it alert-worthy would produce
 * a notification on every upward tick of a rising position.
 *
 * <p>First sighting seeds silently, like every other baseline here: one observation is not a
 * record, and treating it as one would mark every instrument as an all-time high on day one.
 */
@Service
public class ExtremeTrackerService {

	/** One instrument's range, and when each end was set. */
	public record Extreme(BigDecimal high, Instant whenHigh, BigDecimal low, Instant whenLow) {
	}

	/** Which ends were newly set this cycle. */
	public record Flags(boolean newHigh, boolean newLow) {

		static final Flags NONE = new Flags(false, false);

		public boolean any() {
			return this.newHigh || this.newLow;
		}
	}

	public record Outcome(Map<String, Extreme> extremes, Map<String, Flags> flags) {
	}

	/**
	 * @param seed record without reporting, for a first run or a reset
	 */
	public Outcome update(Map<String, Extreme> known, Map<String, BigDecimal> prices, Instant now,
			boolean seed) {
		Map<String, Extreme> updated = new HashMap<>(known);
		Map<String, Flags> flags = new LinkedHashMap<>();

		prices.forEach((isin, price) -> {
			if (Objects.isNull(price) || price.compareTo(BigDecimal.ZERO) <= 0) {
				return;   // an absent or nonsensical price sets no record
			}
			Extreme existing = updated.get(isin);
			if (Objects.isNull(existing)) {
				// One observation is not a record.
				updated.put(isin, new Extreme(price, now, price, now));
				return;
			}
			if (seed) {
				return;
			}

			boolean high = price.compareTo(existing.high()) > 0;
			boolean low = price.compareTo(existing.low()) < 0;
			if (!high && !low) {
				return;
			}
			updated.put(isin, new Extreme(
					high ? price : existing.high(), high ? now : existing.whenHigh(),
					low ? price : existing.low(), low ? now : existing.whenLow()));
			flags.put(isin, new Flags(high, low));
		});

		return new Outcome(Map.copyOf(updated), Map.copyOf(flags));
	}

	public static Flags flagsFor(Map<String, Flags> flags, String isin) {
		return flags.getOrDefault(isin, Flags.NONE);
	}

	/**
	 * Forget instruments that are neither held nor watched, so the record stays bounded.
	 *
	 * <p>Guarded per side, like {@link StatePrunerService}: an empty holdings list beside a full
	 * watchlist is a blip, not a liquidation. One shared live set let the watchlist defeat the
	 * empty guard, and every holding's record was wiped on 05.11.2026.
	 *
	 * @param unpriced named by the broker without a price — present, so kept
	 */
	public Map<String, Extreme> prune(Map<String, Extreme> known, Set<String> held,
			Set<String> watched, Set<String> unpriced) {
		if (held.isEmpty() || watched.isEmpty()) {
			return known;   // an empty side is a blip, not a liquidation
		}
		Map<String, Extreme> kept = new HashMap<>(known);
		kept.keySet().removeIf(isin -> !held.contains(isin) && !watched.contains(isin)
				&& !unpriced.contains(isin));
		return Map.copyOf(kept);
	}
}
