package capital.scalable.agent.schedule.repository;

import java.time.Instant;
import java.util.Date;
import java.util.Optional;

import org.bson.Document;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.MongoTestSupport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * The cycle clock against a real database.
 *
 * <p>The conversion to Spring Data must not change what is on disk — a document written by the
 * hand-rolled implementation has to read back unchanged, or an upgrade reports a monitoring gap
 * that never happened — and must keep the increment server-side, or two overlapping cycles lose
 * one another's count.
 */
@DisplayName("the cycle clock in MongoDB")
class MongoCycleStateRepositoryTest {

	private static final String DATABASE = "agent_cycle_state_test";

	private static MongoTestSupport.Handle mongo;

	private static MongoCycleStateRepository cycles;

	@BeforeAll
	static void connect() {
		mongo = MongoTestSupport.connectTo(DATABASE);
		if (mongo != null) {
			cycles = new MongoCycleStateRepository(mongo.repository(CycleStateDocumentRepository.class));
		}
	}

	@AfterAll
	static void cleanUp() {
		if (mongo != null) {
			mongo.close();
		}
	}

	@BeforeEach
	void requireDatabase() {
		assumeTrue(mongo != null, "no Docker — skipping");
		mongo.dropDatabase();
	}

	@Test
	@DisplayName("no record yet reads as empty and zero")
	void freshInstall() {
		assertThat(cycles.lastCompleted()).isEmpty();
		assertThat(cycles.count()).isZero();
	}

	@Test
	@DisplayName("the first completion creates the record; later ones update it in place")
	void recordAndIncrement() {
		Instant first = Instant.parse("2026-08-11T09:00:00Z");
		cycles.recordCompleted(first);
		cycles.recordCompleted(first.plusSeconds(60));
		cycles.recordCompleted(first.plusSeconds(120));

		assertThat(cycles.lastCompleted()).isEqualTo(Optional.of(first.plusSeconds(120)));
		assertThat(cycles.count()).isEqualTo(3L);
		assertThat(mongo.template().getCollection("cycle_state").countDocuments()).isEqualTo(1);
	}

	@Test
	@DisplayName("a document written by the hand-rolled implementation reads back unchanged")
	void oldFormatStillReads() {
		// Exactly what the MongoOperations-based implementation wrote: no _class hint.
		mongo.template().getCollection("cycle_state").insertOne(new Document("_id", "current")
				.append("lastCompleted", Date.from(Instant.parse("2026-08-10T21:59:00Z")))
				.append("count", 4711L));

		assertThat(cycles.lastCompleted())
				.isEqualTo(Optional.of(Instant.parse("2026-08-10T21:59:00Z")));
		assertThat(cycles.count()).isEqualTo(4711L);

		// And the next completion continues that history rather than restarting it.
		cycles.recordCompleted(Instant.parse("2026-08-11T09:00:00Z"));
		assertThat(cycles.count()).isEqualTo(4712L);
	}
}
