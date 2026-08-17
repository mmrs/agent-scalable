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
			List.of("login", "logout", "broker trade"), List.of("broker transactions"));

	private static MongoTestSupport.Handle mongo;

	private static MongoTradeHistoryRepository history;

	@BeforeAll
	static void connect() {
		mongo = MongoTestSupport.connectTo(DATABASE);
		history = new MongoTradeHistoryRepository(
				mongo.repository(TradeHistoryDocumentRepository.class));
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
	private static void seedWarm() {
		history.cache(List.of(new ObservedTrade(
				new Trade(LocalDate.parse("2026-08-01"), "US2", "US2", Trade.Kind.BUY,
						BigDecimal.ONE, BigDecimal.TEN),
				LocalDateTime.parse("2026-08-01T10:00:00"), "seed", "settled", false)),
				Instant.parse("2026-08-01T00:00:00Z"));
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
		seedWarm();

		TradeNormaliserService normaliser = new TradeNormaliserService();
		normaliser.cacheHistoryWith(history, Duration.ofDays(60), Duration.ofDays(2),
				Clock.fixed(Instant.parse("2026-08-15T12:00:00Z"), ZoneOffset.UTC));

		normaliser.fetch(client);

		// The window has since moved past 14 Aug — only what actually reached the cache answers now.
		assertThat(history.cachedBefore(LocalDateTime.parse("2026-08-20T00:00:00")))
				.extracting(ObservedTrade::txId)
				.contains("recent");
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
		normaliser.cacheHistoryWith(history, Duration.ofDays(60), Duration.ofDays(2),
				Clock.fixed(Instant.parse("2026-08-17T12:00:00Z"), ZoneOffset.UTC));

		assertThat(normaliser.cached(client)).extracting(Trade::isin).containsExactly("US1");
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
		seedWarm();

		TradeNormaliserService normaliser = new TradeNormaliserService();
		normaliser.cacheHistoryWith(history, Duration.ofDays(60), Duration.ofHours(12),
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
		seedWarm();

		TradeNormaliserService normaliser = new TradeNormaliserService();
		normaliser.cacheHistoryWith(history, Duration.ofDays(60), Duration.ofHours(12),
				Clock.fixed(Instant.parse("2026-08-17T23:30:00Z"), ZoneId.of("Europe/Berlin")));

		normaliser.fetch(client);

		// The same instant and the same window as the test above, so the same answer: a window is a
		// duration before an instant, and no zone can make it shorter.
		assertThat(Files.readString(argsFile)).contains("--from-time 2026-08-17T11:30:00Z");
	}
}
