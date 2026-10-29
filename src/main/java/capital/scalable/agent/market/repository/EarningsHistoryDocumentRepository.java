package capital.scalable.agent.market.repository;

import java.util.Collection;
import java.util.List;

import capital.scalable.agent.market.entity.EarningsHistoryEntity;

import org.springframework.data.mongodb.repository.MongoRepository;

/** The {@code earnings_history} collection — one document per symbol. */
public interface EarningsHistoryDocumentRepository
		extends MongoRepository<EarningsHistoryEntity, String> {

	List<EarningsHistoryEntity> findByIsinIn(Collection<String> isins);
}
