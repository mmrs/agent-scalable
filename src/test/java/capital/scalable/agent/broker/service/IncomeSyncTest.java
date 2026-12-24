package capital.scalable.agent.broker.service;

import java.util.ArrayList;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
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
import capital.scalable.agent.broker.model.ObservedTrade;
import capital.scalable.agent.broker.repository.MongoTradeHistoryRepository;
import capital.scalable.agent.broker.repository.ReconciliationStampDocumentRepository;
import capital.scalable.agent.broker.repository.TradeHistoryDocumentRepository;
import capital.scalable.agent.engine.model.Trade;
import capital.scalable.agent.income.model.ObservedIncome;
import capital.scalable.agent.income.repository.IncomeHistoryDocumentRepository;
import capital.scalable.agent.income.repository.IncomeHistoryRepository;
import capital.scalable.agent.income.repository.MongoIncomeHistoryRepository;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Income as the second sink on the sync that already runs.
 *
 * <p>The claim under test is that income rides the trade path rather than duplicating it: one call
 * per tick, one cutoff, one reconciliation. Each of those is a thing a later refactor could undo
 * without any existing test noticing, because today nothing else reads this collection.
 *
 * <p>Against the real store, like {@code TradeHistoryFetchTest}, because what is asserted is what
 * survives into it.
 */
class IncomeSyncTest {

	private static final String DATABASE = "agent_income_sync_test";

	private static final CommandGuard GUARD = new CommandGuard(
			List.of("login", "logout", "broker trade"), List.of("broker transactions", "broker transaction details"));

	private static MongoTestSupport.Handle mongo;

	private static MongoTradeHistoryRepository history;

	private static IncomeHistoryRepository income;

	@BeforeAll
	static void connect() {
		mongo = MongoTestSupport.connectTo(DATABASE);
		history = new MongoTradeHistoryRepository(
				mongo.repository(TradeHistoryDocumentRepository.class),
				mongo.repository(ReconciliationStampDocumentRepository.class),
				mongo.template());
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

	/** A stub `sc` that counts its own invocations into a file, so the call count is assertable. */
	private static String countingScript(Path dir, String stdout) throws IOException {
		Path file = dir.resolve("sc");
		Path counter = dir.resolve("calls");
		Files.writeString(file, "#!/bin/sh\necho x >> '" + counter + "'\ncat <<'JSON'\n"
				+ stdout + "\nJSON\nexit 0\n");
		Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwxr-xr-x"));
		return file.toString();
	}

	/** A stub `sc` that answers a detail read apart from the list. */
	private static String scriptWithDetails(Path dir, String list, String details) throws IOException {
		Path file = dir.resolve("sc");
		Files.writeString(file, "#!/bin/sh\ncase \"$2\" in\n  transaction) cat <<'JSON'\n" + details
				+ "\nJSON\n  ;;\n  *) cat <<'JSON'\n" + list + "\nJSON\n  ;;\nesac\nexit 0\n");
		Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwxr-xr-x"));
		return file.toString();
	}

	private static long calls(Path dir) throws IOException {
		Path counter = dir.resolve("calls");
		return Files.exists(counter) ? Files.readAllLines(counter).size() : 0;
	}

	private static String envelope(String... items) {
		return "{\"ok\": true, \"command\": \"broker.transactions\", \"data\": {\"items\": ["
				+ String.join(", ", items) + "]}}";
	}

	private static String distribution(String id, String when, String amount) {
		return "{\"id\": \"" + id + "\", \"status\": \"SETTLED\", \"type\": \"CASH_TRANSACTION\", "
				+ "\"cash_transaction_type\": \"DISTRIBUTION\", \"description\": \"BYD Co H\", "
				+ "\"related_isin\": \"CNE100000296\", \"amount\": " + amount + ", "
				+ "\"currency\": \"EUR\", \"last_event_datetime\": \"" + when + "\"}";
	}

	private static String trade(String id, String when) {
		return "{\"id\": \"" + id + "\", \"status\": \"settled\", \"side\": \"sell\", "
				+ "\"last_event_datetime\": \"" + when + "\", \"quantity\": 1, "
				+ "\"amount\": 100, \"isin\": \"US1\"}";
	}

	private static void seedWarm(String stampedAt) {
		history.cache(List.of(new ObservedTrade(
				new Trade(LocalDate.parse("2026-08-01"), "US2", "US2", Trade.Kind.BUY,
						BigDecimal.ONE, BigDecimal.TEN),
				LocalDateTime.parse("2026-08-01T10:00:00"), "seed", "settled", false)),
				Instant.parse("2026-08-01T00:00:00Z"));
		history.stampReconciled(Instant.parse(stampedAt));
	}

	private static TradeNormaliserService normaliser(String now) {
		TradeNormaliserService normaliser = new TradeNormaliserService();
		normaliser.cacheHistoryWith(history, Duration.ofDays(30), Duration.ofDays(2),
				Duration.ofDays(1), Clock.fixed(Instant.parse(now), ZoneOffset.UTC));
		normaliser.cacheIncomeWith(income);
		return normaliser;
	}

	@Test
	@DisplayName("income costs the tick no extra broker call")
	void incomeAddsNoBrokerCall(@TempDir Path dir) throws IOException {
		// The whole point of the second sink. A later refactor reaching for a filtered call of its
		// own would still pass every other test in this class, and only fail here.
		String cli = countingScript(dir, envelope(trade("t1", "2026-08-14T14:00:00Z"),
				distribution("i1", "2026-08-14T00:00:00.000Z", "9.95")));
		ScClient client = ScClient.live(cli, GUARD, Duration.ofSeconds(5));
		seedWarm("2026-08-15T11:00:00Z");

		normaliser("2026-08-15T12:00:00Z").fetch(client);

		assertThat(calls(dir))
				.as("one page, one call — income rides the transactions the sync already reads")
				.isEqualTo(1);
		assertThat(income.all()).extracting(stored -> stored.observed().txId())
				.containsExactly("i1");
	}

	@Test
	@DisplayName("a warm tick upserts income rather than duplicating it")
	void warmTicksUpsert(@TempDir Path dir) throws IOException {
		String cli = countingScript(dir,
				envelope(distribution("i1", "2026-08-14T00:00:00.000Z", "9.95")));
		ScClient client = ScClient.live(cli, GUARD, Duration.ofSeconds(5));
		seedWarm("2026-08-15T11:00:00Z");
		TradeNormaliserService normaliser = normaliser("2026-08-15T12:00:00Z");

		normaliser.fetch(client);
		normaliser.fetch(client);
		normaliser.fetch(client);

		// Keyed by the broker's transaction id. Three ticks over one distribution must not report
		// three payments — the figure exists to be reconciled against the broker's own display.
		assertThat(income.all()).hasSize(1);
	}

	@Test
	@DisplayName("the deep pass replaces the income window, so a retracted record disappears")
	void deepPassRemovesRetractedIncome(@TempDir Path dir) throws IOException {
		assertThat(incomeAfterDeepPass(dir, distribution("gone", "2026-08-10T00:00:00.000Z", "5.00")
				.replace("SETTLED", "CANCELLED"))).containsExactly("i1");
	}

	@Test
	@DisplayName("income missing from the list that the broker still has is kept: a lost page or a new date")
	void deepPassKeepsIncomeTheBrokerStillHas(@TempDir Path dir) throws IOException {
		assertThat(incomeAfterDeepPass(dir)).containsExactlyInAnyOrder("i1", "gone");
	}

	/** One deep pass over a stored record named "gone", with what else the list says; the broker still has it. */
	private static List<String> incomeAfterDeepPass(Path dir, String... alsoListed) throws IOException {
		income.cache(List.of(new ObservedIncome("gone", LocalDateTime.parse("2026-08-10T00:00:00"),
				capital.scalable.agent.income.model.IncomeKind.DISTRIBUTION, "SETTLED", "US1",
				"Retracted", "EUR", new BigDecimal("5.00"))),
				Instant.parse("2026-08-10T00:00:00Z"));
		// Owed: no stamp at all, which is what a database that has never reconciled looks like.
		//
		// A trade in the answer too. An answer with none, for a window the cache says had some, is
		// the truncated-fetch case the trade path refuses outright, and income must not be
		// replaced off an answer the tick just declined to trust.
		List<String> listed = new ArrayList<>(List.of(trade("t1", "2026-08-14T14:00:00Z"),
				distribution("i1", "2026-08-14T00:00:00.000Z", "9.95")));
		listed.addAll(List.of(alsoListed));
		String cli = scriptWithDetails(dir, envelope(listed.toArray(String[]::new)),
				"{\"ok\": true, \"data\": {\"result\": {\"id\": \"gone\"}}}");
		ScClient client = ScClient.live(cli, GUARD, Duration.ofSeconds(5));
		history.cache(List.of(new ObservedTrade(
				new Trade(LocalDate.parse("2026-08-01"), "US2", "US2", Trade.Kind.BUY,
						BigDecimal.ONE, BigDecimal.TEN),
				LocalDateTime.parse("2026-08-01T10:00:00"), "seed", "settled", false)),
				Instant.parse("2026-08-01T00:00:00Z"));

		normaliser("2026-08-15T12:00:00Z").fetch(client);

		return income.all().stream().map(stored -> stored.observed().txId()).toList();
	}

	@Test
	@DisplayName("income older than the deep window survives a reconciliation untouched")
	void incomeBeforeTheWindowIsPermanent(@TempDir Path dir) throws IOException {
		// 2023, against a 30-day window: the backfilled history, which no fetch will ever return
		// again. A replace that reached past its own cutoff would erase three years of it.
		income.cache(List.of(new ObservedIncome("old", LocalDateTime.parse("2023-11-20T00:00:00"),
				capital.scalable.agent.income.model.IncomeKind.DISTRIBUTION, "SETTLED", "US1",
				"Old payer", "EUR", new BigDecimal("4.00"))),
				Instant.parse("2023-11-20T00:00:00Z"));
		income.enrich("old", new IncomeHistoryRepository.Figures(new BigDecimal("5.00"),
				new BigDecimal("1.00"), Instant.parse("2023-11-21T00:00:00Z")));
		String cli = countingScript(dir, envelope(trade("t1", "2026-08-14T14:00:00Z"),
				distribution("i1", "2026-08-14T00:00:00.000Z", "9.95")));
		ScClient client = ScClient.live(cli, GUARD, Duration.ofSeconds(5));

		normaliser("2026-08-15T12:00:00Z").fetch(client);

		assertThat(income.all()).extracting(stored -> stored.observed().txId())
				.containsExactlyInAnyOrder("old", "i1");
		assertThat(income.all())
				.filteredOn(stored -> "old".equals(stored.observed().txId()))
				.singleElement()
				.satisfies(stored -> assertThat(stored.grossAmount())
						.as("enrichment older than the window is permanent, not re-fetched")
						.isEqualByComparingTo(new BigDecimal("5.00")));
	}

	@Test
	@DisplayName("a broker answering nothing does not read as the income window retracting")
	void anEmptyAnswerKeepsTheCache(@TempDir Path dir) throws IOException {
		income.cache(List.of(new ObservedIncome("held", LocalDateTime.parse("2026-08-10T00:00:00"),
				capital.scalable.agent.income.model.IncomeKind.DISTRIBUTION, "SETTLED", "US1",
				"Still there", "EUR", new BigDecimal("5.00"))),
				Instant.parse("2026-08-10T00:00:00Z"));
		history.cache(List.of(new ObservedTrade(
				new Trade(LocalDate.parse("2026-08-10"), "US2", "US2", Trade.Kind.BUY,
						BigDecimal.ONE, BigDecimal.TEN),
				LocalDateTime.parse("2026-08-10T10:00:00"), "held-trade", "settled", false)),
				Instant.parse("2026-08-10T00:00:00Z"));
		// A truncated fetch looks exactly like a wholesale retraction. The trade path refuses it,
		// and income must not be deleted by the same tick that refused to delete the trades.
		String cli = countingScript(dir, envelope());
		ScClient client = ScClient.live(cli, GUARD, Duration.ofSeconds(5));

		normaliser("2026-08-15T12:00:00Z").fetch(client);

		assertThat(income.all()).extracting(stored -> stored.observed().txId())
				.containsExactly("held");
	}

	@Test
	@DisplayName("income cached only outside the window does not make an empty answer suspicious")
	void incomeOutsideTheWindowDoesNotBlockTheReplace(@TempDir Path dir) throws IOException {
		// Income arrives about twice a month, so a deep window holding none is ordinary. Judged
		// against the whole collection — three years of it — the refusal below fires on every
		// pass and warns daily on a healthy system. The window is what it must be judged on.
		income.cache(List.of(new ObservedIncome("ancient",
				LocalDateTime.parse("2023-11-20T00:00:00"),
				capital.scalable.agent.income.model.IncomeKind.DISTRIBUTION, "SETTLED", "US1",
				"Old payer", "EUR", new BigDecimal("4.00"))),
				Instant.parse("2023-11-20T00:00:00Z"));

		assertThat(income.countFrom(LocalDateTime.parse("2026-07-16T00:00:00")))
				.as("nothing in the deep window, so an answer without income is not evidence of "
						+ "a truncated fetch")
				.isZero();
		assertThat(income.countFrom(LocalDateTime.parse("2023-01-01T00:00:00")))
				.as("and the record is genuinely there — the count is window-scoped, not blind")
				.isEqualTo(1);
	}

	@Test
	@DisplayName("an answer carrying trades but no income does not wipe the income window")
	void tradesWithoutIncomeDoNotWipeIncome(@TempDir Path dir) throws IOException {
		// The trade path's empty-answer refusal cannot cover this: the answer HAS trades, so that
		// guard passes, and a fetch truncated after the trade pages reads as every distribution
		// in the window being retracted at once.
		//
		// The repository's mass-delete refusal misses it too: one cached record permits deleting
		// that one.
		income.cache(List.of(new ObservedIncome("held", LocalDateTime.parse("2026-08-10T00:00:00"),
				capital.scalable.agent.income.model.IncomeKind.DISTRIBUTION, "SETTLED", "US1",
				"Still there", "EUR", new BigDecimal("5.00"))),
				Instant.parse("2026-08-10T00:00:00Z"));
		income.enrich("held", new IncomeHistoryRepository.Figures(new BigDecimal("6.00"),
				new BigDecimal("1.00"), Instant.parse("2026-08-11T00:00:00Z")));
		String cli = countingScript(dir, envelope(trade("t1", "2026-08-14T14:00:00Z")));
		ScClient client = ScClient.live(cli, GUARD, Duration.ofSeconds(5));

		normaliser("2026-08-15T12:00:00Z").fetch(client);

		assertThat(income.all()).extracting(stored -> stored.observed().txId())
				.as("the record survives, and so does the detail call already spent on it")
				.containsExactly("held");
		assertThat(income.all()).singleElement()
				.satisfies(stored -> assertThat(stored.enriched()).isTrue());
	}

	@Test
	@DisplayName("a record that surfaces after its own window is missed by a warm tick, and caught by the deep pass")
	void lateArrivalNeedsTheDeepPass(@TempDir Path dir) throws IOException {
		// Income is stamped midnight UTC while the refetch window is hours wide, so a record that
		// reaches the feed late falls outside every warm tick. Both halves are asserted, so the
		// coverage is deliberate rather than incidental.
		String cli = countingScript(dir, envelope(trade("t1", "2026-08-14T14:00:00Z"),
				distribution("late", "2026-08-10T00:00:00.000Z", "9.95")));
		ScClient client = ScClient.live(cli, GUARD, Duration.ofSeconds(5));
		seedWarm("2026-08-15T11:00:00Z");

		// Warm: the broker is asked for the last two days only, so a 10 Aug record is not returned
		// in production at all. Here the stub answers anyway, and the record is still cached —
		// which is the point: what loses it is the request, not the writer.
		normaliser("2026-08-15T12:00:00Z").fetch(client);
		assertThat(income.all()).hasSize(1);

		// The deep pass asks for 30 days, which reaches back past the stamp. Nothing is owed yet,
		// so drop the stamp to make one due — exactly what 24h of elapsed time does.
		mongo.emptyDatabase();
		seedWarm("2026-08-01T11:00:00Z");
		normaliser("2026-08-15T12:00:00Z").fetch(client);

		assertThat(income.all())
				.as("the deep window reaches back past the record's own stamp")
				.extracting(stored -> stored.observed().txId())
				.containsExactly("late");
	}
}
