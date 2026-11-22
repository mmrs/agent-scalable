package capital.scalable.agent.console.repository;

import capital.scalable.agent.console.entity.LoginCodeEntity;

import org.springframework.data.mongodb.repository.MongoRepository;

/** The {@code console_login_codes} collection. */
public interface LoginCodeRepository extends MongoRepository<LoginCodeEntity, String> {
}
