package capital.scalable.agent.market.model;

import java.util.Locale;
import java.util.Objects;

/**
 * When in the trading day a company published its results, as the provider states it.
 *
 * <p>{@link #UNKNOWN} covers an empty value, an unrecognised one, and every entry stored before
 * the field existed. None of these is inferred into one of the other three.
 */
public enum ReportTime {

	BEFORE_OPEN,

	DURING_MARKET,

	AFTER_CLOSE,

	UNKNOWN;

	/** The provider's {@code hour} field: {@code bmo}, {@code dmh}, {@code amc}, or anything else. */
	public static ReportTime fromProvider(String hour) {
		if (Objects.isNull(hour)) {
			return UNKNOWN;
		}
		return switch (hour.strip().toLowerCase(Locale.ROOT)) {
			case "bmo" -> BEFORE_OPEN;
			case "dmh" -> DURING_MARKET;
			case "amc" -> AFTER_CLOSE;
			default -> UNKNOWN;
		};
	}

	/** A stored name, or {@link #UNKNOWN} for a row written before the field, or a name since retired. */
	public static ReportTime fromStored(String stored) {
		if (Objects.isNull(stored)) {
			return UNKNOWN;
		}
		for (ReportTime time : values()) {
			if (time.name().equals(stored)) {
				return time;
			}
		}
		return UNKNOWN;
	}

	/** Whether the reporting date's own session is the first to trade on the results. */
	public boolean pricedOnTheDay() {
		return this == BEFORE_OPEN || this == DURING_MARKET;
	}
}
