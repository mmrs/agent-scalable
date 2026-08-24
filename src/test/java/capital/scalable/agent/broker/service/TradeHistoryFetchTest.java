package capital.scalable.agent.broker.service;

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
import java.time.ZoneId;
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

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@code fetch()}'s own contract with the cache, which nothing else covered: every other test here
 * exercises normalising or the repository alone, never the two wired together. Against the real
 * store, because what is being asserted is exactly what survives into it.
 */
class TradeHistoryFetchTest {

	private static final String DATABASE = "agent_trade_fetch_test";

	private static final CommandGuard GUARD = new CommandGuard(
			List.of("login", "logout", "broker trade"),
			// The details read is how a deep pass confirms a trade is really gone before deleting.
			List.of("broker transactions", "broker transaction details"));

	private static MongoTestSupport.Handle mongo;

	private static MongoTradeHistoryRepository history;

	@BeforeAll
	static void connect() {
		mongo = MongoTestSupport.connectTo(DATABASE);
		history = new MongoTradeHistoryRepository(
				mongo.repository(TradeHistoryDocumentRepository.class),
				mongo.repository(ReconciliationStampDocumentRepository.class),
				mongo.template());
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

	/**
	 * A stub answering the list read with {@code stdout} and the details read with a not-found —
	 * the shape the CLI returns for a transaction that no longer exists (exit 0, ok false).
	 */
	private static String scriptWithRetraction(Path dir, String stdout) throws IOException {
		Path file = dir.resolve("sc");
		Files.writeString(file, "#!/bin/sh\n"
				+ "case \"$2\" in\n"
				+ "  transaction) cat <<'JSON'\n"
				+ "{\"ok\": false, \"command\": \"broker.transaction.details\", \"error\": "
				+ "{\"code\": \"broker_transaction_not_found\", \"message\": \"gone\"}}\n"
				+ "JSON\n"
				+ "  ;;\n"
				+ "  *) cat <<'JSON'\n" + stdout + "\nJSON\n"
				+ "  ;;\n"
				+ "esac\n"
				+ "exit 0\n");
		Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwxr-xr-x"));
		return file.toString();
	}

	private static String script(Path dir, String stdout) throws IOException {
		Path file = dir.resolve("sc");
		Files.writeString(file, "#!/bin/sh\ncat <<'JSON'\n" + stdout + "\nJSON\nexit 0\n");
		Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwxr-xr-x"));
		return file.toString();
	}

	private static String trade(String id, String when) {
		return "{\"id\": \"" + id + "\", \"status\": \"settled\", \"side\": \"sell\", "
				+ "\"last_event_datetime\": \"" + when + "\", \"quantity\": 1, "
				+ "\"amount\": 100, \"isin\": \"US1\"}";
	}

	/**
	 * Seeded non-empty AND recently, so a fetch takes the warm path: not just any non-empty
	 * cache, since one older than history-cache clears and goes cold instead — the exact way an
	 * earlier version of these tests accidentally exercised the wrong path.
	 */
	private static void seedWarm(String stampedAt) {
		history.cache(List.of(new ObservedTrade(
				new Trade(LocalDate.parse("2026-08-01"), "US2", "US2", Trade.Kind.BUY,
						BigDecimal.ONE, BigDecimal.TEN),
				LocalDateTime.parse("2026-08-01T10:00:00"), "seed", "settled", false)),
				Instant.parse("2026-08-01T00:00:00Z"));
		// Stamped as production always is after a cold rebuild — without it the fetch owes a
		// reconciliation and the test exercises the deep pass instead of the warm one.
		//
		// The stamp must sit BEHIND the test's own clock: ahead of it reads as untrustworthy
		// and owes a pass all the same, which is how one of these tests once went wrong.
		history.stampReconciled(Instant.parse(stampedAt));
	}

	@Test
	@DisplayName("a warm fetch persists what it observes, not only what a cold rebuild happens to catch")
	void warmFetchPersistsWhatItObserves(@TempDir Path dir) throws IOException {
		// The exact shape of the GoPro gap: a trade settles well inside the live window and a warm
		// fetch sees it. Seeing it must be enough — it must not need a cold rebuild to survive past
		// the day the window rolls beyond it, or it is lost with nothing to show it ever existed.
		String cli = script(dir, "{\"ok\": true, \"command\": \"broker.transactions\", "
				+ "\"data\": {\"items\": [" + trade("recent", "2026-08-14T14:00:00Z") + "]}}");
		ScClient client = ScClient.live(cli, GUARD, Duration.ofSeconds(5));
		seedWarm("2026-08-15T11:00:00Z");

		TradeNormaliserService normaliser = new TradeNormaliserService();
		normaliser.cacheHistoryWith(history, Duration.ofDays(60), Duration.ofDays(2), Duration.ofDays(1),
				Clock.fixed(Instant.parse("2026-08-15T12:00:00Z"), ZoneOffset.UTC));

		normaliser.fetch(client);

		// The window has since moved past 14 Aug — only what actually reached the cache answers now.
		// The seed must survive too: a deep pass would have replaced it away, so its presence is
		// what proves the WARM path ran — the assertion that was once satisfied by either path.
		assertThat(history.cachedBefore(LocalDateTime.parse("2026-08-20T00:00:00")))
				.extracting(ObservedTrade::txId)
				.containsExactlyInAnyOrder("seed", "recent");
	}

	@Test
	@DisplayName("cached() reads the cache and never calls the broker at all")
	void cachedNeverTouchesTheBroker(@TempDir Path dir) throws IOException {
		// A script that fails if it is ever run: the report path must be answerable from the
		// database alone, with a scheduled sync as the only thing that still talks to `sc`.
		Path file = dir.resolve("sc");
		Files.writeString(file, "#!/bin/sh\nexit 1\n");
		Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwxr-xr-x"));
		ScClient client = ScClient.live(file.toString(), GUARD, Duration.ofSeconds(5));

		history.cache(List.of(new ObservedTrade(
				new Trade(LocalDate.parse("2026-08-01"), "US1", "US1", Trade.Kind.BUY,
						BigDecimal.ONE, BigDecimal.TEN),
				LocalDateTime.parse("2026-08-01T10:00:00"), "cached-only", "settled", false)),
				Instant.parse("2026-08-01T00:00:00Z"));

		TradeNormaliserService normaliser = new TradeNormaliserService();
		normaliser.cacheHistoryWith(history, Duration.ofDays(60), Duration.ofDays(2), Duration.ofDays(1),
				Clock.fixed(Instant.parse("2026-08-17T12:00:00Z"), ZoneOffset.UTC));

		assertThat(normaliser.cachedForLedger(client).trades())
				.extracting(Trade::isin).containsExactly("US1");
	}

	@Test
	@DisplayName("the refetch window slides from now, not from midnight")
	void refetchWindowSlidesFromNow(@TempDir Path dir) throws IOException {
		// The point of the redesign: the same window asked for at 23:59 must be the same size as
		// at 00:01, which a calendar-anchored cutoff cannot promise — see what --from-time carries.
		Path argsFile = dir.resolve("args.txt");
		Path cli = dir.resolve("sc");
		Files.writeString(cli, "#!/bin/sh\necho \"$@\" > " + argsFile + "\ncat <<'JSON'\n"
				+ "{\"ok\": true, \"command\": \"broker.transactions\", \"data\": {\"items\": []}}"
				+ "\nJSON\nexit 0\n");
		Files.setPosixFilePermissions(cli, PosixFilePermissions.fromString("rwxr-xr-x"));
		ScClient client = ScClient.live(cli.toString(), GUARD, Duration.ofSeconds(5));
		seedWarm("2026-08-17T23:00:00Z");

		TradeNormaliserService normaliser = new TradeNormaliserService();
		normaliser.cacheHistoryWith(history, Duration.ofDays(60), Duration.ofHours(12), Duration.ofDays(1),
				Clock.fixed(Instant.parse("2026-08-17T23:30:00Z"), ZoneOffset.UTC));

		normaliser.fetch(client);

		// 23:30 minus a 12h window is still the same day — a calendar-day cutoff would have asked
		// from that midnight instead, a window nearly twice this size.
		assertThat(Files.readString(argsFile)).contains("--from-time 2026-08-17T11:30:00Z");
	}

	@Test
	@DisplayName("the refetch window is the size configured, whatever zone the clock carries")
	void refetchWindowIgnoresTheClocksZone(@TempDir Path dir) throws IOException {
		// The bug of 17.08.2026, pinned. The cutoff was read as wall time in the clock's own zone
		// and then handed to the broker as UTC, so in CEST a 12h window asked for 10h. Every test
		// here used a UTC clock, which is exactly why none of them could see it.
		Path argsFile = dir.resolve("args.txt");
		Path cli = dir.resolve("sc");
		Files.writeString(cli, "#!/bin/sh\necho \"$@\" > " + argsFile + "\ncat <<'JSON'\n"
				+ "{\"ok\": true, \"command\": \"broker.transactions\", \"data\": {\"items\": []}}"
				+ "\nJSON\nexit 0\n");
		Files.setPosixFilePermissions(cli, PosixFilePermissions.fromString("rwxr-xr-x"));
		ScClient client = ScClient.live(cli.toString(), GUARD, Duration.ofSeconds(5));
		seedWarm("2026-08-17T23:00:00Z");

		TradeNormaliserService normaliser = new TradeNormaliserService();
		normaliser.cacheHistoryWith(history, Duration.ofDays(60), Duration.ofHours(12), Duration.ofDays(1),
				Clock.fixed(Instant.parse("2026-08-17T23:30:00Z"), ZoneId.of("Europe/Berlin")));

		normaliser.fetch(client);

		// The same instant and the same window as the test above, so the same answer: a window is a
		// duration before an instant, and no zone can make it shorter.
		assertThat(Files.readString(argsFile)).contains("--from-time 2026-08-17T11:30:00Z");
	}
	@Test
	@DisplayName("an owed reconciliation removes a trade the broker no longer lists")
	void owedReconciliationRemovesAVanishedTrade(@TempDir Path dir) throws IOException {
		// In the window, in the cache, gone from the feed — a cancellation after caching. The
		// upserting warm path keeps such a ghost forever; the deep pass must not.
		history.cache(List.of(new ObservedTrade(
				new Trade(LocalDate.parse("2026-08-10"), "US3", "US3", Trade.Kind.BUY,
						BigDecimal.ONE, BigDecimal.TEN),
				LocalDateTime.parse("2026-08-10T10:00:00"), "ghost", "settled", false)),
				Instant.parse("2026-08-10T00:00:00Z"));
		// No stamp: owed. The same state a crash between replace and stamp leaves behind, so
		// this is also the heal-on-next-pass scenario.
		//
		// The broker confirms the ghost is gone when asked directly, which is now what a delete
		// rests on: absence from one window alone would only prove the fetch did not mention it.
		String cli = scriptWithRetraction(dir, "{\"ok\": true, \"command\": \"broker.transactions\", "
				+ "\"data\": {\"items\": [" + trade("fresh", "2026-08-14T14:00:00Z") + "]}}");
		ScClient client = ScClient.live(cli, GUARD, Duration.ofSeconds(5));

		TradeNormaliserService normaliser = new TradeNormaliserService();
		normaliser.cacheHistoryWith(history, Duration.ofDays(60), Duration.ofDays(2), Duration.ofDays(1),
				Clock.fixed(Instant.parse("2026-08-15T12:00:00Z"), ZoneOffset.UTC));
		List<Trade> fetched = normaliser.fetch(client);

		assertThat(fetched).extracting(Trade::isin)
				.as("the retracted trade is gone; the feed's answer stands")
				.containsExactly("US1");
		assertThat(history.all()).extracting(ObservedTrade::txId).containsExactly("fresh");
	}

	@Test
	@DisplayName("a reconciliation already done within its cadence is not repeated")
	void reconciliationWithinCadenceIsNotRepeated(@TempDir Path dir) throws IOException {
		seedWarm("2026-08-17T23:00:00Z");
		String cli = script(dir, "{\"ok\": true, \"command\": \"broker.transactions\", "
				+ "\"data\": {\"items\": []}}");
		ScClient client = ScClient.live(cli, GUARD, Duration.ofSeconds(5));

		TradeNormaliserService normaliser = new TradeNormaliserService();
		normaliser.cacheHistoryWith(history, Duration.ofDays(60), Duration.ofHours(12), Duration.ofDays(1),
				Clock.fixed(Instant.parse("2026-08-17T23:30:00Z"), ZoneOffset.UTC));
		normaliser.fetch(client);

		assertThat(history.all()).extracting(ObservedTrade::txId)
				.as("the warm path upserts; a deep pass would have replaced the seed away")
				.contains("seed");
	}

	@Test
	@DisplayName("a deep pass that fetches nothing keeps the cache and does not stamp")
	void emptyDeepAnswerIsRefused(@TempDir Path dir) throws IOException {
		// Owed (no stamp), and the broker answers a well-formed nothing — maintenance, a
		// from_time regression. Thirty days of cache must not become thirty days of retractions.
		history.cache(List.of(new ObservedTrade(
				new Trade(LocalDate.parse("2026-08-10"), "US4", "US4", Trade.Kind.SELL,
						BigDecimal.ONE, BigDecimal.TEN),
				LocalDateTime.parse("2026-08-10T10:00:00"), "held", "settled", false)),
				Instant.parse("2026-08-10T00:00:00Z"));
		String cli = script(dir, "{\"ok\": true, \"command\": \"broker.transactions\", "
				+ "\"data\": {\"items\": []}}");
		ScClient client = ScClient.live(cli, GUARD, Duration.ofSeconds(5));

		TradeNormaliserService normaliser = new TradeNormaliserService();
		normaliser.cacheHistoryWith(history, Duration.ofDays(60), Duration.ofDays(2), Duration.ofDays(1),
				Clock.fixed(Instant.parse("2026-08-15T12:00:00Z"), ZoneOffset.UTC));
		normaliser.fetch(client);

		assertThat(history.all()).extracting(ObservedTrade::txId)
				.as("the cache outlives a broker that answers nothing")
				.containsExactly("held");
		assertThat(history.lastReconciled())
				.as("an unstamped refusal retries on the next tick")
				.isEmpty();
	}

	@Test
	@DisplayName("reconcile-every zero switches the deep pass off, not to every tick")
	void zeroCadenceDisablesTheDeepPass(@TempDir Path dir) throws IOException {
		// Seeded warm but never stamped: with a cadence, that owes a pass — with zero it must not.
		history.cache(List.of(new ObservedTrade(
				new Trade(LocalDate.parse("2026-08-01"), "US2", "US2", Trade.Kind.BUY,
						BigDecimal.ONE, BigDecimal.TEN),
				LocalDateTime.parse("2026-08-01T10:00:00"), "seed", "settled", false)),
				Instant.parse("2026-08-01T00:00:00Z"));
		String cli = script(dir, "{\"ok\": true, \"command\": \"broker.transactions\", "
				+ "\"data\": {\"items\": [" + trade("recent", "2026-08-14T14:00:00Z") + "]}}");
		ScClient client = ScClient.live(cli, GUARD, Duration.ofSeconds(5));

		TradeNormaliserService normaliser = new TradeNormaliserService();
		normaliser.cacheHistoryWith(history, Duration.ofDays(60), Duration.ofDays(2), Duration.ZERO,
				Clock.fixed(Instant.parse("2026-08-15T12:00:00Z"), ZoneOffset.UTC));
		normaliser.fetch(client);

		assertThat(history.all()).extracting(ObservedTrade::txId)
				.as("the warm path ran: the seed survives, which a deep pass would have replaced away")
				.containsExactlyInAnyOrder("seed", "recent");
	}

}
