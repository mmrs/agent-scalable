package capital.scalable.agent.migration;

import io.mongock.api.annotations.ChangeUnit;

import capital.scalable.agent.market.entity.EarningsCalendarEntity;

import org.springframework.data.mongodb.core.MongoTemplate;

/**
 * Applies {@link EarningsCalendarEntity}'s indexes, which is the TTL on the reporting date.
 *
 * <p>A TTL here and not on the trade-history cache next door, because the two bound different
 * things. Trade history caches a ledger the broker can always re-serve.
 *
 * <p>This cannot be re-served at all — the provider drops past entries within weeks — so what
 * expires is history nobody can rebuild, and the window is long for that reason.
 *
 * <p>Expiry runs from the reporting date rather than from when the row was written, so one index
 * bounds the past without touching the forward calendar: a row goes the retention window after
 * the date it describes, and a date still ahead has not started counting.
 *
 * <p>The window is {@code agent.earnings.calendar.retention}, resolved into the index at creation.
 * As {@code M007} records for the alert journal, changing it later needs a new {@code M00N}: a
 * live index cannot be re-created with different options.
 */
@ChangeUnit(id = "earningsCalendarIndexes-008", order = "008", author = "system")
public class M008EarningsCalendarIndexes extends AbstractCreateIndex<EarningsCalendarEntity> {

	public M008EarningsCalendarIndexes(MongoTemplate mongoTemplate) {
		super(mongoTemplate);
	}

	@Override
	protected Class<EarningsCalendarEntity> getDocumentClass() {
		return EarningsCalendarEntity.class;
	}
}
