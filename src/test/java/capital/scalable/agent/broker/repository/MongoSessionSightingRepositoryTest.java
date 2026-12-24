package capital.scalable.agent.broker.repository;

import java.time.Instant;
import java.util.Objects;

import org.bson.Document;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.MongoTestSupport;
import capital.scalable.agent.broker.entity.SessionSightingEntity;

import static org.assertj.core.api.Assertions.assertThat;

/** Session sightings against a real database: the mode and end read back, and older rows still read. */
@DisplayName("session sightings in MongoDB")
class MongoSessionSightingRepositoryTest {

	private static final Instant SEEN = Instant.parse("2026-11-20T08:00:00Z");

	private static MongoTestSupport.Handle mongo;

	private static MongoSessionSightingRepository sightings;

	@BeforeAll
	static void connect() {
		mongo = MongoTestSupport.connectTo("agent_session_sightings_test");
		sightings = new MongoSessionSightingRepository(mongo.repository(SessionSightingDocumentRepository.class));
	}

	@AfterAll
	static void cleanUp() {
		if (Objects.nonNull(mongo)) {
			mongo.close();
		}
	}

	@BeforeEach
	void empty() {
		mongo.emptyDatabase();
	}

	@Test
	@DisplayName("a sighting reads back with its mode and end, and the newest is the latest first seen")
	void readsBack() {
		sightings.save(new SessionSightingEntity("old", SEEN.minusSeconds(86_400), null));
		SessionSightingEntity full = new SessionSightingEntity("new", SEEN, null).declared("", false)
				.ended(SEEN.plusSeconds(60));
		sightings.save(full);

		assertThat(sightings.find("new")).contains(full);
		assertThat(sightings.newest()).contains(full);
	}

	@Test
	@DisplayName("a sighting stored before the mode was kept reads with none")
	void olderRowsRead() {
		mongo.template().insert(new Document("_id", "pre").append("firstSeenAt", java.util.Date.from(SEEN)),
				SessionSightingEntity.COLLECTION);

		assertThat(sightings.find("pre")).contains(new SessionSightingEntity("pre", SEEN, null));
	}
}
