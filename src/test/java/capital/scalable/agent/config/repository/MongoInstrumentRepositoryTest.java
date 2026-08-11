package capital.scalable.agent.config.repository;

import java.time.Instant;
import java.util.List;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.BaseIT;
import capital.scalable.agent.config.entity.InstrumentEntity;

import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.repository.support.MongoRepositoryFactory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * The stored implementation against a real database.
 *
 * <p>The in-memory contract test pins the semantics; this pins that Mongo delivers them. They are not
 * the same claim: insert-is-not-upsert lives in a duplicate-key failure and the version check lives in
 * a {@code @Version} field the driver compares — two server behaviours a hand-written map cannot
 * demonstrate.
 *
 * <p>The repository is built from the real Spring Data factory rather than hand-implemented, because
 * what is under test includes what the framework does with the entity's annotations.
 */
@DisplayName("the instrument table in MongoDB")
class MongoInstrumentRepositoryTest {

	private static final String DATABASE = "agent_instrument_table_test";

	private static MongoClient client;

	private static MongoTemplate template;

	private static MongoInstrumentRepository instruments;

	@BeforeAll
	static void connect() {
		if (!BaseIT.mongoAvailable()) {
			return;
		}
		client = MongoClients.create(BaseIT.mongoConnectionString());
		template = new MongoTemplate(client, DATABASE);
		instruments = new MongoInstrumentRepository(
				new MongoRepositoryFactory(template).getRepository(InstrumentDocumentRepository.class));
	}

	@AfterAll
	static void cleanUp() {
		if (client != null) {
			client.getDatabase(DATABASE).drop();
			client.close();
		}
	}

	@BeforeEach
	void requireDatabase() {
		assumeTrue(BaseIT.mongoAvailable(), "no Docker — skipping");
		template.getDb().drop();
	}

	private static InstrumentEntity.Change change(String field, String to) {
		return new InstrumentEntity.Change(Instant.parse("2026-08-11T09:00:00Z"), "instruct",
				"asked in chat", field, null, to);
	}

	@Test
	@DisplayName("a second discovery of the same name does not overwrite what was set")
	void insertIsNotUpsert() {
		assertThat(instruments.insertIfAbsent(InstrumentEntity.discovered("US1"))).isTrue();
		instruments.apply("US1", List.of(change("financeSymbol", "AAPL")), null);

		assertThat(instruments.insertIfAbsent(InstrumentEntity.discovered("US1"))).isFalse();
		assertThat(instruments.find("US1")).get()
				.extracting(InstrumentEntity::financeSymbol)
				.as("discovery runs every snapshot; an upsert would blank this once a minute")
				.isEqualTo("AAPL");
	}

	@Test
	@DisplayName("the value and its history entry are written together")
	void valueAndHistoryAreOneWrite() {
		instruments.apply("US2", List.of(change("muted", "true")), null);

		InstrumentEntity stored = instruments.find("US2").orElseThrow();
		assertThat(stored.isMuted()).isTrue();
		assertThat(stored.history()).singleElement()
				.extracting(InstrumentEntity.Change::reason).isEqualTo("asked in chat");
	}

	@Test
	@DisplayName("history is capped at fifty and drops from the front")
	void historyIsCapped() {
		for (int i = 0; i < 60; i++) {
			instruments.apply("US3", List.of(change("financeSymbol", "SYM" + i)), null);
		}

		List<InstrumentEntity.Change> history = instruments.find("US3").orElseThrow().history();
		assertThat(history).hasSize(InstrumentEntity.HISTORY_LIMIT);
		assertThat(history.get(history.size() - 1).to()).isEqualTo("SYM59");
		assertThat(history.get(0).to()).isEqualTo("SYM10");
	}

	@Test
	@DisplayName("a stale version turns a lost update into a detected one")
	void staleVersionIsRefused() {
		InstrumentEntity first = instruments.apply("US4", List.of(change("muted", "true")), null);
		instruments.apply("US4", List.of(change("muted", "false")), first.version());

		assertThatThrownBy(() ->
				instruments.apply("US4", List.of(change("muted", "false")), first.version()))
				.isInstanceOf(InstrumentRepository.ConcurrentEditException.class);
	}

	@Test
	@DisplayName("the version advances on every write, so there is something to compare")
	void versionAdvances() {
		// Without this the check above would pass on a version that is null forever.
		InstrumentEntity first = instruments.apply("US7", List.of(change("muted", "true")), null);
		InstrumentEntity second = instruments.apply("US7", List.of(change("muted", "false")), null);

		assertThat(first.version()).isNotNull();
		assertThat(second.version()).isGreaterThan(first.version());
	}

	@Test
	@DisplayName("an unsettable field is refused before it reaches the database")
	void unknownFieldIsRefused() {
		assertThatThrownBy(() -> instruments.apply("US5", List.of(change("sellProfitPct", "25")),
				null))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("not a settable field");
	}
}
