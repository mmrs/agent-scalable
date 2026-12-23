package capital.scalable.agent.push.repository;

import capital.scalable.agent.config.AlertKind;
import java.util.Set;
import org.springframework.data.mongodb.repository.Update;
import org.springframework.data.mongodb.repository.Query;
import java.time.Instant;
import java.util.List;

import capital.scalable.agent.push.entity.PushSubscriptionEntity;

import org.springframework.data.mongodb.repository.MongoRepository;

/** The {@code push_subscriptions} collection. */
public interface PushSubscriptionRepository extends MongoRepository<PushSubscriptionEntity, String> {

	List<PushSubscriptionEntity> findAllByOrderByCreatedAtDesc();

	/** That one field alone: the row may have been paused, narrowed or removed while the send ran. */
	@Query("{ '_id' : ?0 }")
	@Update("{ '$set' : { 'lastDeliveredAt' : ?1 } }")
	void markDelivered(String id, Instant at);

	/** The kinds alone; zero when nothing changed, the browser being gone or already so. */
	@Query("{ '_id' : ?0 }")
	@Update("{ '$set' : { 'kinds' : ?1 } }")
	long setKinds(String id, Set<AlertKind> kinds);

	/** The pause alone; zero when nothing changed, the browser being gone or already so. */
	@Query("{ '_id' : ?0 }")
	@Update("{ '$set' : { 'pausedUntil' : ?1 } }")
	long setPausedUntil(String id, Instant until);
}
