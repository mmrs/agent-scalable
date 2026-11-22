package capital.scalable.agent.config.repository;

import capital.scalable.agent.config.entity.SettingAuditEntity;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.mongodb.repository.MongoRepository;

/** The {@code settings_audit} collection: every change the sync engine applied. */
public interface SettingAuditRepository extends MongoRepository<SettingAuditEntity, String> {

	/** The newest changes first, a page at a time, for the console's history. */
	Page<SettingAuditEntity> findAllByOrderByAtDesc(Pageable page);
}
