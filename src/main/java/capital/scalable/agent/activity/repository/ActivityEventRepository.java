package capital.scalable.agent.activity.repository;

import java.util.Collection;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.mongodb.repository.MongoRepository;

import capital.scalable.agent.activity.entity.ActivityEventEntity;
import capital.scalable.agent.activity.entity.ActivityEventEntity.Kind;

/** The {@code activity_events} collection. */
public interface ActivityEventRepository extends MongoRepository<ActivityEventEntity, String> {

	Page<ActivityEventEntity> findAllByOrderByAtDesc(Pageable page);

	Page<ActivityEventEntity> findByKindInOrderByAtDesc(Collection<Kind> kinds, Pageable page);

	long countByKind(Kind kind);
}
