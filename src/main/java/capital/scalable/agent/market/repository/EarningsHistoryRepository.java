package capital.scalable.agent.market.repository;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Each symbol's reported quarters, held so a calendar actual can be checked against them. */
public interface EarningsHistoryRepository {

	/** One quarter, by its end date; either figure may be missing. */
	record Quarter(LocalDate period, BigDecimal estimate, BigDecimal actual) {
	}

	/** @param quarters newest first */
	record History(String symbol, String isin, List<Quarter> quarters, Instant fetchedAt) {

		/**
		 * The actuals of quarters ending before the one a report on {@code reportedOn} covers.
		 *
		 * <p>The covered quarter is the latest ending before the reporting date. Leaving it out keeps
		 * the figure under test out of its own yardstick.
		 */
		public List<BigDecimal> actualsBefore(LocalDate reportedOn) {
			Optional<LocalDate> covered = this.quarters.stream().map(Quarter::period)
					.filter(period -> period.isBefore(reportedOn))
					.max(Comparator.naturalOrder());
			return covered.map(end -> this.quarters.stream()
					.filter(quarter -> quarter.period().isBefore(end))
					.map(Quarter::actual)
					.filter(Objects::nonNull)
					.toList()).orElse(List.of());
		}
	}

	Optional<History> read(String symbol);

	/**
	 * The stored history for each instrument, by ISIN, the most recently asked when a corrected
	 * symbol left two. Keyed as the calendar's history is, so a report stored under an old symbol
	 * still finds its quarters.
	 */
	Map<String, History> byIsin(Collection<String> isins);

	/** Merges the quarters in by period, the given ones replacing any stored for the same period. */
	void merge(String symbol, String isin, List<Quarter> quarters, Instant fetchedAt);
}
