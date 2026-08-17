package capital.scalable.agent.schedule.entity;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;

import capital.scalable.agent.engine.service.ExtremeTrackerService;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * One instrument's running high and low, one document per instrument.
 *
 * <p>The figures are {@code String} fields on purpose: a {@code BigDecimal} round-tripped through
 * a double is how a price stops being the price, and the string is the format the hand-rolled
 * implementation shipped — changing the field type would orphan every stored record.
 *
 * <p>No TTL, and none may be added — an expired high would re-fire as a fresh record the day the
 * price next moved (design D10).
 */
@Document(ExtremeStateEntity.COLLECTION)
public record ExtremeStateEntity(

		@Id String isin,

		String high,
		Instant whenHigh,
		String low,
		Instant whenLow) {

	public static final String COLLECTION = "extreme_state";

	public static ExtremeStateEntity of(String isin, ExtremeTrackerService.Extreme extreme) {
		return new ExtremeStateEntity(isin,
				Objects.isNull(extreme.high()) ? null : extreme.high().toPlainString(), extreme.whenHigh(),
				Objects.isNull(extreme.low()) ? null : extreme.low().toPlainString(), extreme.whenLow());
	}

	public ExtremeTrackerService.Extreme toExtreme() {
		return new ExtremeTrackerService.Extreme(
				Objects.isNull(this.high) ? null : new BigDecimal(this.high), this.whenHigh,
				Objects.isNull(this.low) ? null : new BigDecimal(this.low), this.whenLow);
	}
}
