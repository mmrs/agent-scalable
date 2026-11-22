package capital.scalable.agent.migration;

import io.mongock.api.annotations.ChangeUnit;

import capital.scalable.agent.console.entity.SettingChangeEntity;

import org.springframework.data.mongodb.core.MongoTemplate;

/** Creates {@code console_setting_changes} with its TTL index, so an unconfirmed change leaves by itself. */
@ChangeUnit(id = "consoleSettingChanges-028", order = "028", author = "system")
public class M028ConsoleSettingChanges extends AbstractCreateIndex<SettingChangeEntity> {

	public M028ConsoleSettingChanges(MongoTemplate mongoTemplate) {
		super(mongoTemplate);
	}

	@Override
	protected Class<SettingChangeEntity> getDocumentClass() {
		return SettingChangeEntity.class;
	}
}
