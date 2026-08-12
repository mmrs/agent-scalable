package capital.scalable.agent.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.mongodb.core.MongoTemplate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The configured database is the database that gets used.
 *
 * <p>Worth its own test because the failure is silent and total: if the URI is ignored, the driver
 * falls back to localhost and a default database, so production would run against whatever happens
 * to be on the machine while every log line still reads as success. That is the one shape of
 * misconfiguration {@code ProdDatabaseGuard} cannot catch — the guard inspects the property, and
 * the property being correct is not the same as the property being used.
 */
@SpringBootTest(properties = {
		// The URI names one database and the explicit property names another, on purpose:
		// which one wins is the thing under test. Nothing here ever connects — the asserts read
		// resolved names — but booting the context does try one read, and without the timeout
		// that read waits the driver's default thirty seconds for a database that is not there.
		"spring.mongodb.uri=mongodb://localhost:27017/uri_probe_db?serverSelectionTimeoutMS=250",
		"spring.mongodb.database=explicit_probe_db",
		"agent.security.token=uri-probe-token-that-is-long-enough",
		"agent.monitor.enabled=false",
})
class MongoUriIsHonouredTest {

	@Autowired
	private MongoTemplate mongo;

	private String databaseInUse() {
		return this.mongo.getMongoDatabaseFactory().getMongoDatabase().getName();
	}

	@Test
	@DisplayName("the explicit database property outranks the one inside the URI")
	void explicitDatabaseWins() {
		// This is what lets an Atlas connection string be pasted exactly as issued. Atlas ends
		// its string at `/?retryWrites=…` with no database in it, and Spring rejects that with
		// "Database name must not be empty" — so the name is declared in application.yaml
		// instead. If the URI silently won, that declaration would do nothing and every install
		// would be back to editing the credential by hand.
		assertThat(databaseInUse()).isEqualTo("explicit_probe_db");
	}

	@Test
	@DisplayName("the database is never the driver's own default")
	void neverFallsBackToTheDriverDefault() {
		// The original reason this file exists. If configuration were ignored entirely the
		// driver would pick its own default against localhost, and every log line would still
		// read as success — the one misconfiguration ProdDatabaseGuard cannot catch, because it
		// inspects the property and the property being right is not the property being used.
		assertThat(databaseInUse()).isNotEqualTo("test").isNotBlank();
	}
}
