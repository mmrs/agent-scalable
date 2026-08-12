package capital.scalable.agent.schedule.repository;

import java.time.Instant;

import capital.scalable.agent.schedule.entity.CycleStateEntity;

import org.springframework.data.mongodb.repository.MongoRepository;
import org.springframework.data.mongodb.repository.Query;
import org.springframework.data.mongodb.repository.Update;

/**
 * The {@code cycle_state} collection, as Spring Data exposes it.
 */
public interface CycleStateDocumentRepository extends MongoRepository<CycleStateEntity, String> {

	/**
	 * Stamp the completion and increment the count in one server-side write, so two cycles that
	 * somehow overlap cannot lose one another's increment — the property a read-modify-write
	 * {@code save} would silently give up.
	 *
	 * @return how many documents matched; zero means no record exists yet and the caller inserts
	 */
	@Query("{ '_id': ?0 }")
	@Update("{ '$set': { 'lastCompleted': ?1 }, '$inc': { 'count': 1 } }")
	long applyCompleted(String id, Instant when);
}
