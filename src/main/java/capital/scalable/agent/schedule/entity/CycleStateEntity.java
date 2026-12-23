package capital.scalable.agent.schedule.entity;

import java.time.Instant;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * When the monitor last completed a cycle, one document.
 *
 * <p>No TTL, and none may be added: this timestamp is precisely what a later run compares against
 * to notice cycles missed while the machine slept (design D10).
 */
@Document(CycleStateEntity.COLLECTION)
public record CycleStateEntity(

		@Id String id,

		Instant lastCompleted,

		Long count) {

	public static final String COLLECTION = "cycle_state";

	public static final String CURRENT = "current";

	/** The same stamp for the daily P/L notice: when a day was last announced. */
	public static final String PNL_NOTICE = "pnl-notice";

	public static CycleStateEntity first(Instant when) {
		return new CycleStateEntity(CURRENT, when, 1L);
	}
}
