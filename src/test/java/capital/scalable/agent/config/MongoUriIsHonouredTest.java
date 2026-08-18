package capital.scalable.agent.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.BaseIT;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The configured database is the database that gets used.
 *
 * <p>Worth its own test because the failure is silent and total: if the URI is ignored, the driver
 * falls back to localhost and a default database, so production would run against whatever is on
 * the machine while every log line still reads as success.
 *
 * <p>It is the one shape of misconfiguration {@code ProdDatabaseGuard} cannot catch — the guard
 * inspects the property, and the property being correct is not the same as the property being
 * used.
 */
@SpringBootTest(properties = {
		// The URI names one database and the explicit property names another, on purpose: which
		// one wins is the thing under test.
		//
		// The URI is supplied dynamically below, pointing at the test container — the context has
		// to boot for real now that there are no in-memory repositories behind it.
		"spring.mongodb.database=explicit_probe_db",
		"agent.security.token=uri-probe-token-that-is-long-enough",
		"agent.monitor.enabled=false",
})
class MongoUriIsHonouredTest {

	@DynamicPropertySource
	static void mongo(DynamicPropertyRegistry registry) {
		// A database inside the URI, which the explicit property above must outrank.
		registry.add("spring.mongodb.uri", () -> BaseIT.mongoConnectionString() + "/uri_probe_db");
	}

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
		// "Database name must not be empty" — so the name is declared in application.yaml instead.
		//
		// If the URI silently won, that declaration would do nothing and every install would be
		// back to editing the credential by hand.
		assertThat(databaseInUse()).isEqualTo("explicit_probe_db");
	}

	@Test
	@DisplayName("the database is never the driver's own default")
	void neverFallsBackToTheDriverDefault() {
		// The original reason this file exists. If configuration were ignored entirely the
		// driver would pick its own default against localhost, and every log line would still
		// read as success.
		//
		// The one misconfiguration ProdDatabaseGuard cannot catch, because it inspects the
		// property and the property being right is not the property being used.
		assertThat(databaseInUse()).isNotEqualTo("test").isNotBlank();
	}
}
