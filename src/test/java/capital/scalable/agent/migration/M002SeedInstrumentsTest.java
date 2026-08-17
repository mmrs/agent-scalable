package capital.scalable.agent.migration;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.config.entity.InstrumentEntity;
import capital.scalable.agent.MongoTestSupport;
import capital.scalable.agent.config.repository.InstrumentDocumentRepository;
import capital.scalable.agent.config.repository.MongoInstrumentRepository;
import capital.scalable.agent.config.repository.InstrumentRepository;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The shipped table is 78 hand-made symbol mappings. Carrying them and never applying them would report
 * no earnings at all while appearing to work, which is what this pins — first that they are all there,
 * then that seeding never overwrites a row somebody has since changed.
 */
class M002SeedInstrumentsTest {
	private static final String DATABASE = "agent_seed_instruments_test";

	private static MongoTestSupport.Handle mongo;

	private static InstrumentRepository store;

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
		mongo.dropDatabase();
	}


	private static final Clock CLOCK =
			Clock.fixed(Instant.parse("2026-08-11T09:00:00Z"), ZoneOffset.UTC);

	@Test
	@DisplayName("the shipped table is read, with its symbols")
	void tableIsRead() {
		List<InstrumentEntity> rows = M002SeedInstruments.shipped();

		assertThat(rows).hasSize(78);
		assertThat(rows).filteredOn(row -> row.financeSymbol() != null)
				.as("no symbols read — earnings would return nothing")
				.hasSizeGreaterThan(50);
		assertThat(rows).allSatisfy(row -> {
			assertThat(row.isin()).as("every row needs an id").isNotBlank();
			assertThat(row.name()).as("%s has no name", row.isin()).isNotBlank();
		});
	}

	@Test
	@DisplayName("a known mapping resolves to the symbol the market-data API uses")
	void knownMappingResolves() {
		assertThat(M002SeedInstruments.shipped())
				.filteredOn(row -> "US02079K3059".equals(row.isin()))
				.singleElement()
				.satisfies(alphabet -> assertThat(alphabet.financeSymbol()).isEqualTo("GOOGL"));
	}

	@Test
	@DisplayName("the mute that was in the tracked file is carried into the table")
	void muteSurvivesTheMove() {
		// The cutover's worst failure mode: a mute set on request that quietly stops applying, so the
		// name starts alerting again with nothing saying it changed.
		assertThat(M002SeedInstruments.shipped())
				.filteredOn(InstrumentEntity::isMuted)
				.as("TE Connectivity was muted on request on 11.08.2026")
				.extracting(InstrumentEntity::isin)
				.contains("IE000IVNQZ81");
	}

	@Test
	@DisplayName("seeding twice leaves a changed row alone")
	void seedingNeverOverwrites() {
		InstrumentRepository instruments = store;
		M002SeedInstruments.seedInto(instruments);
		instruments.apply("US02079K3059", List.of(new InstrumentEntity.Change(
				Instant.parse("2026-08-11T09:00:00Z"), "instruct", "stop telling me about this one",
				"muted", null, "true")), null);

		int inserted = M002SeedInstruments.seedInto(instruments);

		assertThat(inserted).isZero();
		assertThat(instruments.find("US02079K3059")).get()
				.extracting(InstrumentEntity::isMuted)
				.as("the shipped file is the older answer; a chat change is the current one")
				.isEqualTo(true);
	}
}
