package capital.scalable.agent.push.repository;

import java.util.List;

import capital.scalable.agent.push.entity.PushSubscriptionEntity;

import org.springframework.data.mongodb.repository.MongoRepository;

/** The {@code push_subscriptions} collection. */
public interface PushSubscriptionRepository extends MongoRepository<PushSubscriptionEntity, String> {

	List<PushSubscriptionEntity> findAllByOrderByCreatedAtDesc();
}
