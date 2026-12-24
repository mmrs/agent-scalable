package capital.scalable.agent.push.repository;

import java.time.Instant;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.MongoTestSupport;
import capital.scalable.agent.config.AlertKind;
import capital.scalable.agent.push.entity.PushSubscriptionEntity;

import static org.assertj.core.api.Assertions.assertThat;

/** "No kind" and "every kind" differ by null against empty, so the store must keep them apart. */
@DisplayName("a browser's kinds survive the store: empty stays empty, null stays null")
class PushSubscriptionRepositoryTest {

	private static final String DATABASE = "agent_push_subscriptions_test";

	private static MongoTestSupport.Handle mongo;

	private static PushSubscriptionRepository repository;

	@BeforeAll
	static void connect() {
		mongo = MongoTestSupport.connectTo(DATABASE);
		repository = mongo.repository(PushSubscriptionRepository.class);
	}

	@AfterAll
	static void cleanUp() {
		if (Objects.nonNull(mongo)) {
			mongo.close();
		}
	}

	@BeforeEach
	void requireDatabase() {
		mongo.emptyDatabase();
	}

	private static PushSubscriptionEntity browser(String id, Set<AlertKind> kinds) {
		return new PushSubscriptionEntity(id, "https://push.example/" + id, "key", "auth", "Test",
				Instant.EPOCH, null).withKinds(kinds);
	}

	@Test
	@DisplayName("an empty choice reads back empty, so the browser still takes no kind")
	void emptyStaysEmpty() {
		repository.save(browser("none", EnumSet.noneOf(AlertKind.class)));
		repository.save(browser("all", null));

		PushSubscriptionEntity none = repository.findById("none").orElseThrow();
		assertThat(none.kinds()).isNotNull().isEmpty();
		assertThat(none.takes(AlertKind.SELL, Instant.EPOCH)).isFalse();
		assertThat(repository.findById("all").orElseThrow().kinds()).isNull();

		assertThat(repository.setKinds("all", Set.of())).isEqualTo(1);
		assertThat(repository.findById("all").orElseThrow().kinds()).isNotNull().isEmpty();
		assertThat(repository.setKinds("none", null)).isEqualTo(1);
		assertThat(repository.findById("none").orElseThrow().kinds()).isNull();
		assertThat(repository.setKinds("none", null)).as("the same value again changes no row").isZero();
		assertThat(repository.setKinds("gone", null)).isZero();
		assertThat(repository.existsById("gone")).isFalse();
	}
}
