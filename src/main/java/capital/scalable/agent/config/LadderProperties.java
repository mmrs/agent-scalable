package capital.scalable.agent.config;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.math.BigDecimal;
import java.util.List;

/**
 * One re-alert ladder pair: the gates for each direction, rung by rung.
 *
 * <p>The rung is the count of consecutive same-direction fires; the last entry repeats forever,
 * so the list's own length is the cap and a one-element list is exactly the old scalar gate.
 *
 * <p>Empty and non-positive are startup failures — an absent gate is a name allowed to speak
 * every cycle, which is never what a missing line of yaml meant.
 *
 * <p>Monotonicity is deliberately not enforced: descending is the expected shape, but a V is
 * legitimate policy. The resolved ladders are logged once at startup instead.
 */
public record LadderProperties(

		@NotEmpty(message = "the up ladder is required and must not be empty — gates are never defaulted in code")
		List<@NotNull @Positive(message = "every up-ladder rung must be positive") BigDecimal> up,

		@NotEmpty(message = "the down ladder is required and must not be empty — gates are never defaulted in code")
		List<@NotNull @Positive(message = "every down-ladder rung must be positive") BigDecimal> down) {
}
