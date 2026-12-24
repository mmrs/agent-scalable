package capital.scalable.agent.config.repository;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.MongoTestSupport;
import capital.scalable.agent.config.entity.InstrumentEntity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * What the instrument repository must do, against the real store — the in-memory double it once
 * exercised is retired, so the contract and the mechanisms now live in one place.
 *
 * <p>Four of these guard properties that are easy to lose and silent when lost: an insert that
 * refuses to overwrite, and a version check that reports a concurrent edit rather than picking a
 * winner.
 *
 * <p>Also a history that drops its oldest entry rather than growing without bound, and a seed that
 * fills a blank row rather than skipping it.
 */
class InstrumentRepositoryContractTest {

	private static final String DATABASE = "agent_instrument_contract_test";

	private static MongoTestSupport.Handle mongo;

	private static InstrumentRepository store;

	private final InstrumentRepository instruments = store;

	@BeforeAll
	static void connect() {
		mongo = MongoTestSupport.connectTo(DATABASE);
		store = new MongoInstrumentRepository(
				mongo.repository(InstrumentDocumentRepository.class));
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

	private static InstrumentEntity.Change change(String field, String from, String to) {
		return new InstrumentEntity.Change(Instant.parse("2026-08-11T09:00:00Z"), "instruct",
				"because I said so", field, from, to);
	}

	@Test
	@DisplayName("discovery inserts a row and never overwrites one that exists")
	void insertIsNotAnUpsert() {
		// Discovery runs on every snapshot. An upsert here would replace a symbol somebody set
		// deliberately with the null it just failed to find, once a minute, silently.
		assertThat(this.instruments.insertIfAbsent(InstrumentEntity.discovered("US1"))).isTrue();
		this.instruments.apply("US1", List.of(change("financeSymbol", null, "AAPL")), null);

		assertThat(this.instruments.insertIfAbsent(InstrumentEntity.discovered("US1"))).isFalse();
		assertThat(this.instruments.find("US1")).get()
				.extracting(InstrumentEntity::financeSymbol).isEqualTo("AAPL");
	}

	@Test
	@DisplayName("a change is stored with the sentence that caused it")
	void appliesAndRecords() {
		InstrumentEntity result =
				this.instruments.apply("US2", List.of(change("muted", null, "true")), null);

		assertThat(result.isMuted()).isTrue();
		assertThat(result.history()).singleElement().satisfies(entry -> {
			assertThat(entry.field()).isEqualTo("muted");
			assertThat(entry.reason()).isEqualTo("because I said so");
			assertThat(entry.by()).isEqualTo("instruct");
		});
		assertThat(result.updatedBy()).isEqualTo("instruct");
	}

	@Test
	@DisplayName("a stale version is reported, not silently overwritten")
	void concurrentEditIsRefused() {
		InstrumentEntity first =
				this.instruments.apply("US3", List.of(change("muted", null, "true")), null);
		this.instruments.apply("US3", List.of(change("muted", "true", "false")), first.version());

		// The laptop still holds the version it read before the desktop wrote.
		assertThatThrownBy(() -> this.instruments.apply("US3",
				List.of(change("muted", "true", "false")), first.version()))
				.isInstanceOf(InstrumentRepository.ConcurrentEditException.class)
				.hasMessageContaining("changed elsewhere");
	}

	@Test
	@DisplayName("history keeps the most recent fifty and drops from the front")
	void historyIsCapped() {
		for (int i = 0; i < InstrumentEntity.HISTORY_LIMIT + 10; i++) {
			this.instruments.apply("US4", List.of(change("financeSymbol", null, "SYM" + i)), null);
		}

		InstrumentEntity stored = this.instruments.find("US4").orElseThrow();
		assertThat(stored.history()).hasSize(InstrumentEntity.HISTORY_LIMIT);
		assertThat(stored.history().get(stored.history().size() - 1).to())
				.as("the newest change survives").isEqualTo("SYM59");
		assertThat(stored.history().get(0).to())
				.as("the oldest was dropped, which is why the origin is kept outside the list")
				.isEqualTo("SYM10");
	}

	@Test
	@DisplayName("the origin survives every truncation")
	void originOutlivesTheHistory() {
		this.instruments.apply("US7", List.of(change("muted", null, "true")), null);
		for (int i = 0; i < InstrumentEntity.HISTORY_LIMIT + 5; i++) {
			this.instruments.apply("US7", List.of(change("financeSymbol", null, "SYM" + i)), null);
		}

		assertThat(this.instruments.find("US7").orElseThrow().createdReason())
				.as("why the row exists at all is the one thing the cap must not eat")
				.isEqualTo("because I said so");
	}

	@Test
	@DisplayName("an expired row is inactive without being deleted")
	void expiryDoesNotDestroyHistory() {
		InstrumentEntity muted = new InstrumentEntity("US5", "Name", null, true, null, null, null, null,
				Instant.parse("2026-08-01T00:00:00Z"), "instruct", "mute for a week",
				Instant.parse("2026-08-01T00:00:00Z"), "instruct", 1L,
				Instant.parse("2026-08-08T00:00:00Z"), List.of());

		assertThat(muted.isActive(Instant.parse("2026-08-11T09:00:00Z"))).isFalse();
		assertThat(muted.createdReason()).isEqualTo("mute for a week");
	}

	@Test
	@DisplayName("an unsettable field is refused rather than quietly ignored")
	void unknownFieldIsRefused() {
		// The whole reason for moving off YAML: Spring skips keys it does not recognise, so a typo
		// looked exactly like success. A store that accepted anything would reintroduce that.
		assertThatThrownBy(() ->
				this.instruments.apply("US6", List.of(change("sellProfitPct", null, "25")), null))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("not a settable field");
	}

	@Test
	@DisplayName("seeding fills a row discovery left blank, and never overwrites a set value")
	void seedCompletesADiscoveredRow() {
		// The permanent-damage case: a cycle discovers a held instrument before the seeding migration
		// runs, insertIfAbsent is refused for it, and nothing retries a recorded migration — so the
		// shipped name and symbol would never land.
		this.instruments.insertIfAbsent(InstrumentEntity.discovered("US0378331005"));
		this.instruments.apply("US0378331005", List.of(change("financeSymbol", null, "SET-BY-HAND")),
				null);

		boolean written = this.instruments.seed(new InstrumentEntity("US0378331005", "Apple", "AAPL",
				null, null, null, null, null, null, "seed", "shipped", null, "seed", null, null,
				List.of()));

		assertThat(written).isTrue();
		assertThat(this.instruments.find("US0378331005")).get().satisfies(row -> {
			assertThat(row.name()).as("the blank field is filled").isEqualTo("Apple");
			assertThat(row.financeSymbol()).as("a value somebody set survives")
					.isEqualTo("SET-BY-HAND");
		});
	}

	@Test
	@DisplayName("seeding a row that already knows everything writes nothing")
	void seedIsIdempotent() {
		InstrumentEntity shipped = new InstrumentEntity("US1", "Apple", "AAPL", null, null, null, null, null,
				null, "seed", "shipped", null, "seed", null, null, List.of());

		assertThat(this.instruments.seed(shipped)).as("first time inserts").isTrue();
		assertThat(this.instruments.seed(shipped)).as("second time has nothing to add").isFalse();
	}

	@Test
	@DisplayName("a version for a row that no longer exists is a conflict, not a fresh row")
	void expectedVersionOnAMissingRowIsRefused() {
		// Otherwise a change applied to nothing reports success, which is the one case the parameter
		// exists to catch.
		assertThatThrownBy(() -> this.instruments.apply("US-GONE",
				List.of(change("muted", "true", "false")), 3L))
				.isInstanceOf(InstrumentRepository.ConcurrentEditException.class)
				.hasMessageContaining("changed elsewhere");
		assertThat(this.instruments.find("US-GONE")).isEmpty();
	}
}
