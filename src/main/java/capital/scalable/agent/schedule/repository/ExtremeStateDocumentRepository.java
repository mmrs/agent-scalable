package capital.scalable.agent.schedule.repository;

import java.util.Collection;

import capital.scalable.agent.schedule.entity.ExtremeStateEntity;

import org.springframework.data.mongodb.repository.MongoRepository;

/**
 * The {@code extreme_state} collection, as Spring Data exposes it.
 */
public interface ExtremeStateDocumentRepository
		extends MongoRepository<ExtremeStateEntity, String> {

	/** The forgetting half of a save: a pruned instrument left behind would resurrect on load. */
	long deleteByIsinNotIn(Collection<String> keep);
}
