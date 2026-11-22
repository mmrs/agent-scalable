package capital.scalable.agent.migration;

import io.mongock.api.annotations.ChangeUnit;

import capital.scalable.agent.config.entity.SettingAuditEntity;

import org.springframework.data.mongodb.core.MongoTemplate;

/**
 * Creates {@code settings_audit} with its indexes. {@code settings} itself needs none beyond its
 * {@code _id}, and is created by the first seed, before Mongock runs.
 */
@ChangeUnit(id = "settingsAudit-027", order = "027", author = "system")
public class M027SettingsAudit extends AbstractCreateIndex<SettingAuditEntity> {

	public M027SettingsAudit(MongoTemplate mongoTemplate) {
		super(mongoTemplate);
	}

	@Override
	protected Class<SettingAuditEntity> getDocumentClass() {
		return SettingAuditEntity.class;
	}
}
