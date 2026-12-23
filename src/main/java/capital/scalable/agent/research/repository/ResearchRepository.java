package capital.scalable.agent.research.repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import capital.scalable.agent.research.entity.ResearchEntity;
import capital.scalable.agent.research.model.ResearchKind;

import org.springframework.data.mongodb.repository.MongoRepository;

public interface ResearchRepository extends MongoRepository<ResearchEntity, String> {

	Optional<ResearchEntity> findFirstByKindAndStatusOrderByProducedAtDesc(ResearchKind kind, String status);

	Optional<ResearchEntity> findFirstByKindAndStatusAndDayOrderByProducedAtDesc(ResearchKind kind,
			String status, String day);

	List<ResearchEntity> findByKindOrderByProducedAtDesc(ResearchKind kind);

	Optional<ResearchEntity> findFirstByKindAndStatusAndProducedAtGreaterThanEqualOrderByProducedAtDesc(
			ResearchKind kind, String status, Instant since);
}
