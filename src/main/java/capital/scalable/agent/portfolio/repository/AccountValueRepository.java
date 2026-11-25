package capital.scalable.agent.portfolio.repository;

import java.util.List;

import capital.scalable.agent.portfolio.entity.AccountValueEntity;

import org.springframework.data.mongodb.repository.MongoRepository;

/** The {@code account_value_history} collection. */
public interface AccountValueRepository extends MongoRepository<AccountValueEntity, String> {

	List<AccountValueEntity> findAllByOrderByDateAsc();
}
