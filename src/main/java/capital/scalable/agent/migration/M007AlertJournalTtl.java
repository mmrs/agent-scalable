package capital.scalable.agent.migration;

import io.mongock.api.annotations.ChangeUnit;
import io.mongock.api.annotations.Execution;

import capital.scalable.agent.reports.entity.AlertJournalEntity;

import org.springframework.data.mongodb.core.MongoTemplate;

/**
 * Bounds the alert journal, which shipped without a TTL.
 *
 * <p>A migration rather than a changed annotation: a live index cannot be re-created with
 * different options, and {@code M006} had already put a plain {@code alert_journal_at} on the
 * deployed database.
 *
 * <p>So that one is dropped before the TTL index takes its place. On a database that never saw
 * M006's version the drop finds nothing, which is not an error.
 */
@ChangeUnit(id = "alertJournalTtl-007", order = "007", author = "system")
public class M007AlertJournalTtl extends AbstractCreateIndex<AlertJournalEntity> {

	private static final String SUPERSEDED = "alert_journal_at";

	public M007AlertJournalTtl(MongoTemplate mongoTemplate) {
		super(mongoTemplate);
	}

	@Override
	protected Class<AlertJournalEntity> getDocumentClass() {
		return AlertJournalEntity.class;
	}

	@Execution
	@Override
	public void changeSet() {
		try {
			this.mongoTemplate.indexOps(AlertJournalEntity.class).dropIndex(SUPERSEDED);
		}
		catch (RuntimeException ex) {
			// Absent on a database that never ran M006's version of the index.
		}
		super.changeSet();
	}
}
