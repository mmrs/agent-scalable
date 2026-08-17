package capital.scalable.agent.config.repository;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.MongoBackedIT;
import capital.scalable.agent.config.entity.InstrumentEntity;

import org.springframework.beans.factory.annotation.Autowired;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@code createdAt} and {@code updatedAt} are actually filled in.
 *
 * <p>Written because they were not. Boot does not enable Mongo auditing by default, so when the
 * {@code AuditorAware} was removed the {@code @EnableMongoAuditing} that came with it went too.
 *
 * <p>The annotations on the entity became decoration — null forever, which reads exactly like a row
 * nothing has written to yet.
 *
 * <p>In a real context on purpose. {@code MongoInstrumentRepositoryTest} builds its repository from
 * {@code new MongoRepositoryFactory(template)}, which registers no entity callbacks, so it cannot see
 * this either way — the thing under test here is the wiring, not the repository.
 */
@DisplayName("instrument timestamps")
class InstrumentAuditingTest extends MongoBackedIT {

	@Autowired
	private InstrumentDocumentRepository documents;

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
	@DisplayName("a discovered row gets both stamps")
	void discoveredRowIsStamped() {
		// The half of a two-implementation comparison that survives the in-memory double's
		// retirement: the callback is the only stamping mechanism left, so it must fire here.
		InstrumentEntity stored = this.documents.insert(InstrumentEntity.discovered("US1"));

		assertThat(stored.createdAt()).isNotNull();
		assertThat(stored.updatedAt()).isNotNull();
	}

	private static InstrumentEntity.Change change(String field, String to) {
		return new InstrumentEntity.Change(java.time.Instant.now(), "instruct", "asked in chat", field,
				null, to);
	}
}
