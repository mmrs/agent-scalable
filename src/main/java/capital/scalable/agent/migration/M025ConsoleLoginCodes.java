package capital.scalable.agent.migration;

import io.mongock.api.annotations.ChangeUnit;

import capital.scalable.agent.console.entity.LoginCodeEntity;

import org.springframework.data.mongodb.core.MongoTemplate;

/** Creates {@code console_login_codes} with its TTL index, so an unused code leaves by itself. */
@ChangeUnit(id = "consoleLoginCodes-025", order = "025", author = "system")
public class M025ConsoleLoginCodes extends AbstractCreateIndex<LoginCodeEntity> {

	public M025ConsoleLoginCodes(MongoTemplate mongoTemplate) {
		super(mongoTemplate);
	}

	@Override
	protected Class<LoginCodeEntity> getDocumentClass() {
		return LoginCodeEntity.class;
	}
}
