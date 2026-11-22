package capital.scalable.agent.migration;

import io.mongock.api.annotations.ChangeUnit;

import capital.scalable.agent.console.entity.SignInEntity;

import org.springframework.data.mongodb.core.MongoTemplate;

/** Creates {@code console_sign_ins} with its indexes; a sign-in leaves at its absolute end. */
@ChangeUnit(id = "consoleSignIns-026", order = "026", author = "system")
public class M026ConsoleSignIns extends AbstractCreateIndex<SignInEntity> {

	public M026ConsoleSignIns(MongoTemplate mongoTemplate) {
		super(mongoTemplate);
	}

	@Override
	protected Class<SignInEntity> getDocumentClass() {
		return SignInEntity.class;
	}
}
