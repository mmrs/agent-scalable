package capital.scalable.agent.console.repository;

import org.springframework.data.mongodb.repository.MongoRepository;

import capital.scalable.agent.console.entity.SettingChangeEntity;

/** The {@code console_setting_changes} collection. */
public interface SettingChangeRepository extends MongoRepository<SettingChangeEntity, String> {

	/** Removes the change only if it still carries this code; the count says whether this call won. */
	long deleteByUsernameAndHash(String username, String hash);
}
