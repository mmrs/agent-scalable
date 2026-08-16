package capital.scalable.agent.migration;

import io.mongock.api.annotations.ChangeUnit;

import capital.scalable.agent.reports.entity.AlertJournalEntity;

import org.springframework.data.mongodb.core.MongoTemplate;

/** Applies {@link AlertJournalEntity}'s time index, which the index page's query sorts on. */
@ChangeUnit(id = "alertJournalIndexes-006", order = "006", author = "system")
public class M006AlertJournalIndexes extends AbstractCreateIndex<AlertJournalEntity> {

	public M006AlertJournalIndexes(MongoTemplate mongoTemplate) {
		super(mongoTemplate);
	}

	@Override
	protected Class<AlertJournalEntity> getDocumentClass() {
		return AlertJournalEntity.class;
	}
}
