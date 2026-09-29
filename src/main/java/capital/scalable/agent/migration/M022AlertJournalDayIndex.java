package capital.scalable.agent.migration;

import java.util.List;

import io.mongock.api.annotations.ChangeUnit;
import io.mongock.api.annotations.Execution;

import capital.scalable.agent.reports.entity.AlertJournalEntity;

import org.springframework.data.mongodb.core.MongoTemplate;

/**
 * Applies {@link AlertJournalEntity}'s indexes, which now include one on {@code day}.
 *
 * <p>The journal used to be read only as "the most recent sections", served by the TTL index on
 * {@code at}. It is a report of its own now and is read a day at a time, every quarter hour,
 * against a collection that holds a year — a full scan each time without this.
 *
 * <p>The base class resolves every index the entity declares, so the TTL index is re-issued here
 * too. Identical options make that a no-op — but a {@code journal-retention} changed since M007
 * ran would make it an {@code IndexOptionsConflict}, which Mongock turns into a failed boot.
 *
 * <p>So both are dropped first, M007's own pattern: a drop that finds nothing is not an error,
 * and the annotations are then the single description of what the collection carries.
 */
@ChangeUnit(id = "alertJournalDayIndex-022", order = "022", author = "system")
public class M022AlertJournalDayIndex extends AbstractCreateIndex<AlertJournalEntity> {

	private static final List<String> REBUILT = List.of("alert_journal_day", "alert_journal_ttl");

	public M022AlertJournalDayIndex(MongoTemplate mongoTemplate) {
		super(mongoTemplate);
	}

	@Override
	protected Class<AlertJournalEntity> getDocumentClass() {
		return AlertJournalEntity.class;
	}

	@Execution
	@Override
	public void changeSet() {
		for (String index : REBUILT) {
			try {
				this.mongoTemplate.indexOps(AlertJournalEntity.class).dropIndex(index);
			}
			catch (RuntimeException ex) {
				// Absent on a database that has not carried this one before.
			}
		}
		super.changeSet();
	}
}
