package capital.scalable.agent.ingest.service;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import capital.scalable.agent.MongoTestSupport;
import capital.scalable.agent.broker.client.CommandGuard;
import capital.scalable.agent.broker.client.ScClient;
import capital.scalable.agent.broker.service.TradeNormaliserService;
import capital.scalable.agent.income.repository.IncomeHistoryDocumentRepository;
import capital.scalable.agent.income.repository.IncomeHistoryRepository;
import capital.scalable.agent.income.repository.MongoIncomeHistoryRepository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The one-time pass that collects income older than the sync's window.
 *
 * <p>Two properties matter and neither is obvious from reading it: the request is bounded — one
 * filtered call, not a page-through of the whole history — and running it twice changes nothing.
 * The second is what makes it safe to hand to someone who cannot remember whether they ran it.
 */
class IncomeBackfillServiceTest {

	private static final String DATABASE = "agent_income_backfill_test";

	private static final CommandGuard GUARD = new CommandGuard(
			List.of("login", "logout", "broker trade"), List.of("broker transactions"));

	private static final Clock CLOCK =
			Clock.fixed(Instant.parse("2026-08-23T12:00:00Z"), ZoneOffset.UTC);

	private static MongoTestSupport.Handle mongo;

	private static IncomeHistoryRepository income;

	@BeforeAll
	static void connect() {
		mongo = MongoTestSupport.connectTo(DATABASE);
		income = new MongoIncomeHistoryRepository(
				mongo.repository(IncomeHistoryDocumentRepository.class));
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

	/** Records its own argv, so what was asked of the broker is assertable. */
	private static ScClient client(Path dir, String stdout) throws IOException {
		Path file = dir.resolve("sc");
		Files.writeString(file, "#!/bin/sh\necho \"$@\" >> '" + dir.resolve("argv") + "'\n"
				+ "cat <<'JSON'\n" + stdout + "\nJSON\nexit 0\n");
		Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwxr-xr-x"));
		return ScClient.live(file.toString(), GUARD, Duration.ofSeconds(5));
	}

	private static List<String> argv(Path dir) throws IOException {
		Path recorded = dir.resolve("argv");
		return Files.exists(recorded) ? Files.readAllLines(recorded) : List.of();
	}

	private static final String TWO_RECORDS = """
			{"ok": true, "command": "broker.transactions", "data": {"items": [
			  {"id": "CASH_1", "status": "SETTLED", "type": "CASH_TRANSACTION",
			   "cash_transaction_type": "DISTRIBUTION", "description": "BYD Co H",
			   "related_isin": "CNE100000296", "amount": 9.95, "currency": "EUR",
			   "last_event_datetime": "2023-11-20T00:00:00.000Z"},
			  {"id": "CASH_2", "status": "SETTLED", "type": "CASH_TRANSACTION",
			   "cash_transaction_type": "INTEREST", "amount": 3.39, "currency": "EUR",
			   "last_event_datetime": "2025-07-01T00:00:00.000Z"}]}}
			""";

	private static IncomeBackfillService service() {
		return new IncomeBackfillService(new TradeNormaliserService(), income, CLOCK,
				"DISTRIBUTION,INTEREST,TAX,TAX_RETURN");
	}

	@Test
	@DisplayName("one filtered call brings back history the sync would never ask for")
	void seedsHistoryInOneCall(@TempDir Path dir) throws IOException {
		IncomeBackfillService.Seeded seeded = service().seed(client(dir, TWO_RECORDS));

		assertThat(seeded.fetched()).isEqualTo(2);
		assertThat(seeded.written()).isEqualTo(2);
		assertThat(income.all()).extracting(stored -> stored.observed().txId())
				.containsExactlyInAnyOrder("CASH_1", "CASH_2");
		assertThat(argv(dir))
				.as("bounded: one call, not a page-through of four years of transactions")
				.hasSize(1);
	}

	@Test
	@DisplayName("the four kinds are asked for as a repeated flag, not one joined value")
	void kindsAreRepeatedFlags(@TempDir Path dir) throws IOException {
		service().seed(client(dir, TWO_RECORDS));

		// `--type-filter A,B` is one unrecognised value to the CLI. The flag is repeatable, and a
		// map-valued flag would have quietly collapsed it into that.
		assertThat(argv(dir).getFirst())
				.contains("--type-filter DISTRIBUTION")
				.contains("--type-filter INTEREST")
				.contains("--type-filter TAX")
				.contains("--type-filter TAX_RETURN");
	}

	@Test
	@DisplayName("an empty kind list is refused rather than run unfiltered")
	void emptyKindsIsRefused(@TempDir Path dir) throws IOException {
		// An empty list reaches the CLI as no --type-filter at all, so the one bounded call
		// becomes a page-through of the whole transaction history — silently, since the result
		// would still report a plausible count.
		IncomeBackfillService blank = new IncomeBackfillService(new TradeNormaliserService(),
				income, CLOCK, "  , ,");
		ScClient client = client(dir, TWO_RECORDS);

		assertThatThrownBy(() -> blank.seed(client))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("income-kinds");

		assertThat(argv(dir)).as("refused before the broker was asked anything").isEmpty();
	}

	@Test
	@DisplayName("running it twice adds nothing and changes no stored figure")
	void secondRunIsANoOp(@TempDir Path dir) throws IOException {
		IncomeBackfillService service = service();
		service.seed(client(dir, TWO_RECORDS));
		// Enrichment attached between the two runs is what a plain overwrite would destroy.
		income.enrich("CASH_1", new IncomeHistoryRepository.Figures(new BigDecimal("12.07"),
				new BigDecimal("2.12"), Instant.parse("2026-08-23T10:00:00Z")));

		IncomeBackfillService.Seeded again = service.seed(client(dir, TWO_RECORDS));

		assertThat(again.written()).isZero();
		assertThat(again.alreadyHeld()).isEqualTo(2);
		assertThat(income.all()).hasSize(2);
		assertThat(income.all())
				.filteredOn(stored -> "CASH_1".equals(stored.observed().txId()))
				.singleElement()
				.satisfies(stored -> {
					assertThat(stored.grossAmount()).isEqualByComparingTo(new BigDecimal("12.07"));
					assertThat(stored.enriched())
							.as("a re-run must not send an enriched record back to the work list")
							.isTrue();
				});
	}
}
