package capital.scalable.agent.config;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** What the earnings reaction report measures after each report, and what the digest repeats. */
@Validated
@ConfigurationProperties(prefix = "agent.earnings.reaction")
public record EarningsReactionProperties(

		/** Trading days after the report, one column each, all from the same base close. */
		@NotEmpty(message = "agent.earnings.reaction.windows is required")
		List<Integer> windows,

		/**
		 * The window whose close moves an event from Active to History; one of the above. Separate
		 * from the longest, so a long column does not hold every report in Active for months.
		 */
		@NotNull(message = "agent.earnings.reaction.active-until is required")
		Integer activeUntil,

		/** The windows the digest's first slot names once they close; a subset of the above. */
		@NotNull(message = "agent.earnings.reaction.digest-windows is required (empty for none)")
		List<Integer> digestWindows,

		/** Entries for one instrument this close together are one report, measured once. */
		@NotNull(message = "agent.earnings.reaction.same-report-within is required")
		Duration sameReportWithin,

		/** An estimate or actual more than this times the stock's largest earlier actual is flagged. */
		@NotNull(message = "agent.earnings.reaction.eps-mismatch-ratio is required")
		BigDecimal epsMismatchRatio,

		/** Earlier quarters with an actual needed before the check runs; fewer is unchecked. */
		@NotNull(message = "agent.earnings.reaction.eps-check-min-quarters is required")
		Integer epsCheckMinQuarters) implements Supplier<EarningsReactionProperties> {

	/** A record is its own fixed supplier: a test passes one where a reader takes live settings. */
	@Override
	public EarningsReactionProperties get() {
		return this;
	}


	public EarningsReactionProperties {
		if (Objects.nonNull(windows)) {
			windows.forEach(days -> {
				if (Objects.isNull(days) || days < 1) {
					throw new IllegalArgumentException(
							"agent.earnings.reaction.windows must be trading days of 1 or more");
				}
			});
			windows = List.copyOf(windows.stream().sorted().distinct().toList());
		}
		if (Objects.nonNull(activeUntil)
				&& (Objects.isNull(windows) || !windows.contains(activeUntil))) {
			throw new IllegalArgumentException("agent.earnings.reaction.active-until must be one "
					+ "of agent.earnings.reaction.windows");
		}
		if (Objects.nonNull(digestWindows)) {
			List<Integer> known = Objects.isNull(windows) ? List.of() : windows;
			digestWindows.forEach(days -> {
				if (!known.contains(days)) {
					throw new IllegalArgumentException("agent.earnings.reaction.digest-windows "
							+ "must each be one of agent.earnings.reaction.windows");
				}
			});
			digestWindows = List.copyOf(digestWindows.stream().sorted().distinct().toList());
		}
		if (Objects.nonNull(sameReportWithin) && sameReportWithin.isNegative()) {
			throw new IllegalArgumentException(
					"agent.earnings.reaction.same-report-within must not be negative");
		}
		if (Objects.nonNull(epsMismatchRatio) && epsMismatchRatio.compareTo(BigDecimal.ONE) <= 0) {
			throw new IllegalArgumentException(
					"agent.earnings.reaction.eps-mismatch-ratio must be above 1");
		}
		if (Objects.nonNull(epsCheckMinQuarters) && epsCheckMinQuarters < 1) {
			throw new IllegalArgumentException(
					"agent.earnings.reaction.eps-check-min-quarters must be 1 or more");
		}
	}

	/** The last column, which decides how far ahead sessions are projected. */
	public int longestWindow() {
		return this.windows.get(this.windows.size() - 1);
	}
}
