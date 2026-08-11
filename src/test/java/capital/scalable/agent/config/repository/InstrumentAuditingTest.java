package capital.scalable.agent.config.repository;

import java.util.List;

import capital.scalable.agent.config.entity.InstrumentEntity;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * {@code createdAt} and {@code updatedAt} are actually filled in.
 *
 * <p>Written because they were not. Boot does not enable Mongo auditing by default, so when the
 * {@code AuditorAware} was removed the {@code @EnableMongoAuditing} that came with it went too, and the
 * annotations on the entity became decoration — null forever, which reads exactly like a row nothing has
 * written to yet.
 *
 * <p>In a real context on purpose. {@code MongoInstrumentRepositoryTest} builds its repository from
 * {@code new MongoRepositoryFactory(template)}, which registers no entity callbacks, so it cannot see
 * this either way — the thing under test here is the wiring, not the repository.
 */
@SpringBootTest(properties = { "agent.monitor.enabled=false", "agent.broker.fixtures=" })
@DisplayName("instrument timestamps")
class InstrumentAuditingTest {

	@DynamicPropertySource
	static void mongo(DynamicPropertyRegistry registry) {
		registry.add("spring.mongodb.uri",
				() -> capital.scalable.agent.BaseIT.mongoConnectionString() + "/agent_auditing_test");
		registry.add("spring.mongodb.database", () -> "agent_auditing_test");
	}

	@Autowired
	private InstrumentDocumentRepository documents;

	@Autowired
	private MongoTemplate mongo;

	@BeforeEach
	void requireDatabase() {
		assumeTrue(capital.scalable.agent.BaseIT.mongoAvailable(), "no Docker — skipping");
		this.documents.deleteAll();
	}

	@Test
	@DisplayName("an inserted row gets a created and an updated stamp")
	void insertIsStamped() {
		InstrumentEntity saved = this.documents.insert(InstrumentEntity.discovered("US0378331005"));

		assertThat(saved.createdAt()).as("no @EnableMongoAuditing in the context?").isNotNull();
		assertThat(saved.updatedAt()).isNotNull();
	}

	@Test
	@DisplayName("a later save moves updatedAt and leaves createdAt alone")
	void updateMovesOnlyTheModifiedStamp() {
		// The distinction the refresh window keys off: a stale updatedAt means a change that never
		// takes effect, and a moving createdAt loses when the row first appeared.
		new MongoInstrumentRepository(this.documents)
				.apply("US0378331005", List.of(change("muted", "true")), null);
		// Read back rather than using what save returned: Mongo keeps milliseconds and an Instant
		// carries nanoseconds, so comparing a persisted stamp against an in-memory one fails on
		// precision alone and says nothing about auditing.
		InstrumentEntity first = this.documents.findById("US0378331005").orElseThrow();

		new MongoInstrumentRepository(this.documents)
				.apply("US0378331005", List.of(change("muted", "false")), first.version());
		InstrumentEntity second = this.documents.findById("US0378331005").orElseThrow();

		assertThat(second.createdAt()).isEqualTo(first.createdAt());
		assertThat(second.updatedAt()).isAfterOrEqualTo(first.updatedAt());
		assertThat(second.isMuted()).as("and the change itself landed").isFalse();
	}

	@Test
	@DisplayName("the stored path and the in-memory one agree that both stamps are set")
	void bothImplementationsStamp() {
		// They set these by different mechanisms — a callback here, by hand there — so this is the one
		// place the two can silently disagree.
		InstrumentEntity stored = this.documents.insert(InstrumentEntity.discovered("US1"));
		InstrumentEntity memory = new InMemoryInstrumentRepository(
				java.time.Clock.systemUTC()).apply("US1", List.of(change("muted", "true")), null);

		assertThat(stored.createdAt()).isNotNull();
		assertThat(memory.createdAt()).isNotNull();
		assertThat(stored.updatedAt()).isNotNull();
		assertThat(memory.updatedAt()).isNotNull();
	}

	private static InstrumentEntity.Change change(String field, String to) {
		return new InstrumentEntity.Change(java.time.Instant.now(), "instruct", "asked in chat", field,
				null, to);
	}
}
