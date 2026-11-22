package capital.scalable.agent.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Net contribution, the money-weighted return and the projection built on them.
 *
 * <p>Every scenario rate here is an assumption the page labels as configured, never as measured.
 */
@Validated
@ConfigurationProperties(prefix = "agent.projection")
public record ProjectionProperties(

		/** Months ahead each projection is stated for; the longest also bounds the chart. */
		@NotEmpty(message = "agent.projection.horizons-months is required")
		List<Integer> horizonsMonths,

		/** Annual rates, as fractions, projected beside the measured rate and zero. Empty for none. */
		@NotNull(message = "agent.projection.scenario-rates is required (empty for none)")
		List<BigDecimal> scenarioRates,

		/**
		 * Case-insensitive globs over a movement's description; a match is not new money.
		 *
		 * <p>Matched movements leave both net contribution and the rate, and are listed by name.
		 */
		@NotNull(message = "agent.projection.excluded-descriptions is required (empty for none)")
		List<String> excludedDescriptions) {

	public ProjectionProperties {
		if (Objects.nonNull(horizonsMonths)) {
			horizonsMonths.forEach(months -> {
				if (Objects.isNull(months) || months < 1) {
					throw new IllegalArgumentException(
							"agent.projection.horizons-months must be whole months of 1 or more");
				}
			});
			horizonsMonths = List.copyOf(horizonsMonths.stream().sorted().distinct().toList());
		}
		if (Objects.nonNull(scenarioRates)) {
			scenarioRates.forEach(rate -> {
				if (Objects.isNull(rate) || rate.compareTo(BigDecimal.ONE.negate()) <= 0) {
					throw new IllegalArgumentException(
							"agent.projection.scenario-rates must each be above -1 (-100%)");
				}
			});
			scenarioRates = List.copyOf(scenarioRates);
		}
		if (Objects.nonNull(excludedDescriptions)) {
			excludedDescriptions = List.copyOf(excludedDescriptions);
		}
	}

	/** The longest horizon, which the chart runs to. */
	public int longestHorizon() {
		return this.horizonsMonths.get(this.horizonsMonths.size() - 1);
	}

	/**
	 * Where the bisection looks for the annual rate, and when it stops. Numerics rather than a
	 * preference, so fixed in code; a test passes its own to check the bounds.
	 *
	 * <p>A root outside {@code [lower, upper]} is reported as undetermined, never as the nearer bound.
	 */
	public record Solver(

			@NotNull(message = "agent.projection.solver.lower is required")
			Double lower,

			@NotNull(message = "agent.projection.solver.upper is required")
			Double upper,

			@NotNull(message = "agent.projection.solver.tolerance is required")
			Double tolerance,

			@NotNull(message = "agent.projection.solver.max-iterations is required")
			Integer maxIterations) {

		/** -99% to +1000% a year, to a billionth, in at most 200 halvings. */
		public static final Solver DEFAULT = new Solver(-0.99, 10.0, 1.0e-9, 200);

		public Solver {
			if (Objects.nonNull(lower) && lower <= -1.0) {
				throw new IllegalArgumentException(
						"agent.projection.solver.lower must be above -1: (1 + rate) is raised to a power");
			}
			if (Objects.nonNull(lower) && Objects.nonNull(upper) && lower >= upper) {
				throw new IllegalArgumentException(
						"agent.projection.solver.lower must be below agent.projection.solver.upper");
			}
			if (Objects.nonNull(tolerance) && tolerance <= 0) {
				throw new IllegalArgumentException(
						"agent.projection.solver.tolerance must be above zero");
			}
			if (Objects.nonNull(maxIterations) && maxIterations < 1) {
				throw new IllegalArgumentException(
						"agent.projection.solver.max-iterations must be 1 or more");
			}
		}
	}
}
