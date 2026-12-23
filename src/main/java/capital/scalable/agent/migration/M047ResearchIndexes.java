package capital.scalable.agent.migration;

import capital.scalable.agent.research.entity.ResearchEntity;

import io.mongock.api.annotations.ChangeUnit;

import org.springframework.data.mongodb.core.MongoTemplate;

/** Applies {@link ResearchEntity}'s indexes: the newest-first lookup per kind and the retention TTL. */
@ChangeUnit(id = "researchIndexes-047", order = "047", author = "system")
public class M047ResearchIndexes extends AbstractCreateIndex<ResearchEntity> {

	public M047ResearchIndexes(MongoTemplate mongoTemplate) {
		super(mongoTemplate);
	}

	@Override
	protected Class<ResearchEntity> getDocumentClass() {
		return ResearchEntity.class;
	}
}
