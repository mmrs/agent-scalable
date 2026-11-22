package capital.scalable.agent.config;

import java.util.List;

import org.bson.Document;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.AgentServerApplication;
import capital.scalable.agent.BaseIT;
import capital.scalable.agent.MongoTestSupport;

import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** A value in the database that does not validate refuses the launch, naming the key. */
class InvalidSettingStopsTheLaunchTest {

	@Test
	@DisplayName("an invalid stored value stops startup and names the key")
	void invalidValueStopsTheLaunch() {
		// The fixture run suffixes the database name, so the document goes where the launch reads.
		try (MongoTestSupport.Handle mongo = MongoTestSupport.connectTo("settings_launch-fixtures")) {
			mongo.template().getCollection(SettingsStore.COLLECTION).insertOne(
					new Document("_id", "agent.watch.up").append("value", List.of(-1.0)));

			assertThatThrownBy(() -> new SpringApplicationBuilder(AgentServerApplication.class)
					.profiles("test")
					.web(WebApplicationType.NONE)
					// Arguments, not properties(): those are defaults, below the test profile's URI.
					.run("--spring.mongodb.uri=" + BaseIT.mongoConnectionString(),
							"--spring.mongodb.database=settings_launch",
							"--agent.broker.fixtures=tests/fixtures",
							"--agent.monitor.enabled=false",
							"--agent.security.token=test-token-that-is-long-enough-32ch")
					.close())
					.hasStackTraceContaining("agent.watch.up");
		}
	}
}
