package capital.scalable.agent.ingest.service;

import capital.scalable.agent.schedule.service.RateLimitBreakerService;
import capital.scalable.agent.config.LiveSettings;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

import capital.scalable.agent.broker.client.ScClient;
import capital.scalable.agent.broker.exception.BrokerException;
import capital.scalable.agent.config.PriceProperties;
import capital.scalable.agent.portfolio.model.PriceBar;
import capital.scalable.agent.portfolio.model.PriceExtremes;
import capital.scalable.agent.portfolio.repository.PriceHistoryRepository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.when;

/**
 * Seeding reaches a real account, so what it refuses to do matters as much as what it writes.
 *
 * <p>Written after the first live run lost an instrument: 86 chart calls at the client's own
 * interval is roughly 54 a minute, the broker refused at about that rate, and the service quietly
 * carried on through the refusal instead of stopping.
 */
@DisplayName("the price seed")
class PriceBackfillServiceTest {

	private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");

	private static final Clock FIXED =
			Clock.fixed(Instant.parse("2026-08-22T10:00:00Z"), ZoneOffset.UTC);

	/** Records what was asked to be written, so the reduction can be asserted directly. */
	private static final class RecordingStore implements PriceHistoryRepository {

	private final Map<String, Map<LocalDate, BigDecimal>> seeded = new LinkedHashMap<>();

		/** Instruments the store already holds history for. */
		private final java.util.Set<String> known = new java.util.HashSet<>();

		@Override
		public int seed(String isin, Map<LocalDate, BigDecimal> closes, String currency,
				Instant at, String timeframe) {
			this.seeded.put(isin, new LinkedHashMap<>(closes));
			return closes.size();
		}

		@Override
		public void capture(List<Observation> observations, LocalDate date, Instant at) {
		}

		@Override
		public Map<String, List<PriceBar>> between(List<String> isins, LocalDate from,
				LocalDate to) {
			return Map.of();
		}

		@Override
		public java.util.Optional<PriceBar> on(String isin, LocalDate date) {
			return java.util.Optional.empty();
		}

		@Override
		public Map<String, PriceBar> on(List<String> isins, LocalDate date) {
			return Map.of();
		}

		@Override
		public java.util.Optional<PriceBar> latestBefore(String isin, LocalDate exclusiveEnd) {
			return java.util.Optional.empty();
		}

		@Override
		public java.util.Optional<PriceBar> latestOnOrBefore(String isin, LocalDate target) {
			return java.util.Optional.empty();
		}

		/** Instruments recorded as asked-and-empty, by the timeframe that asked. */
		final Map<String, String> marked = new LinkedHashMap<>();

		@Override
		public boolean markAsked(String isin, String timeframe, Instant at) {
			this.marked.put(isin, timeframe);
			return true;
		}

		/** Instruments the broker has already said it has no more history for. */
		private final Map<String, Floor> floors = new LinkedHashMap<>();

		private Instant askedAt = Instant.now(FIXED);

		record Floor(LocalDate date, String timeframe) {
		}

		@Override
		public Map<String, Coverage> coverage(List<String> isins, LocalDate from) {
			Map<String, Coverage> out = new LinkedHashMap<>();
			for (String isin : isins) {
				if (this.known.contains(isin)) {
					out.put(isin, new Coverage(200, LocalDate.of(2026, 2, 23), null, null));
				}
				else if (this.floors.containsKey(isin)) {
					out.put(isin, new Coverage(17, this.floors.get(isin).date(),
							this.floors.get(isin).timeframe(), this.askedAt));
				}
			}
			return out;
		}

		@Override
		public Map<String, LocalDate> earliestDates(List<String> isins) {
			Map<String, LocalDate> out = new LinkedHashMap<>();
			isins.stream().filter(this.known::contains)
					.forEach(isin -> out.put(isin, LocalDate.of(2026, 2, 23)));
			return out;
		}

		@Override
		public java.util.Optional<LocalDate> earliestDate(String isin) {
			return this.known.contains(isin)
					? java.util.Optional.of(LocalDate.of(2026, 2, 23)) : java.util.Optional.empty();
		}

		@Override
		public boolean hasSuspectedSplitBetween(String isin, LocalDate from, LocalDate to) {
			return false;
		}

		@Override
		public java.util.Optional<PriceExtremes> extremes(String isin, LocalDate from,
				LocalDate to) {
			return java.util.Optional.empty();
		}
	}

	private static PriceProperties properties() {
		// Zero pause: the delay is real in production and pure wall-clock here.
		return new PriceProperties(new BigDecimal("35"), new BigDecimal("0.03"),
				List.of(1, 7), 2, Duration.ZERO, "6m", 2, new BigDecimal("90"), Duration.ofDays(30));
	}

	private static JsonNode chart(String... stamps) {
		StringBuilder points = new StringBuilder();
		for (int i = 0; i < stamps.length; i += 2) {
			points.append(points.isEmpty() ? "" : ",")
					.append("{\"mid_price\":").append(stamps[i + 1])
					.append(",\"timestamp_utc\":\"").append(stamps[i]).append("\"}");
		}
		return tools.jackson.databind.json.JsonMapper.builder().build()
				.readTree("{\"data\":{\"data_points\":[" + points + "]}}");
	}

	@Test
	@DisplayName("only the timeframes that give one point per trading day are accepted")
	void onlyDailyTimeframes() {
		assertThat(PriceBackfillService.isDailyTimeframe("3m")).isTrue();
		assertThat(PriceBackfillService.isDailyTimeframe("6m")).isTrue();
		// 7d and 1m are intraday, 1y is every third day, max is monthly — each would leave a grid
		// that does not match what capture writes.
		assertThat(PriceBackfillService.isDailyTimeframe("7d")).isFalse();
		assertThat(PriceBackfillService.isDailyTimeframe("1m")).isFalse();
		assertThat(PriceBackfillService.isDailyTimeframe("1y")).isFalse();
		assertThat(PriceBackfillService.isDailyTimeframe("max")).isFalse();
		assertThat(PriceBackfillService.isDailyTimeframe(null)).isFalse();
	}

	@Test
	@DisplayName("a day's last point is its close, however many the series carries")
	void theLastPointOfADayWins() {
		ScClient client = mock(ScClient.class);
		when(client.run(any(), anyMap())).thenReturn(chart(
				"2026-08-20T09:00:00Z", "100",
				"2026-08-20T15:00:00Z", "104",
				"2026-08-20T20:59:00Z", "102",
				"2026-08-21T20:59:00Z", "110"));
		RecordingStore store = new RecordingStore();

		new PriceBackfillService(client, store, BERLIN, FIXED, properties())
				.seed(List.of("X"), "3m", "EUR");

		assertThat(store.seeded.get("X"))
				.containsEntry(LocalDate.of(2026, 8, 20), new BigDecimal("102"))
				.containsEntry(LocalDate.of(2026, 8, 21), new BigDecimal("110"))
				.hasSize(2);
	}

	@Test
	@DisplayName("today is never seeded — a live series ends on a price, not a close")
	void todayIsSkipped() {
		ScClient client = mock(ScClient.class);
		when(client.run(any(), anyMap())).thenReturn(chart(
				"2026-08-21T20:59:00Z", "110",
				"2026-08-22T09:30:00Z", "115"));
		RecordingStore store = new RecordingStore();

		new PriceBackfillService(client, store, BERLIN, FIXED, properties())
				.seed(List.of("X"), "3m", "EUR");

		assertThat(store.seeded.get("X"))
				.as("22 Aug is today; its last point is the current price")
				.containsOnlyKeys(LocalDate.of(2026, 8, 21));
	}

	@Test
	@DisplayName("a point is filed under the market's civil day, not the UTC one")
	void theCivilDayDecides() {
		ScClient client = mock(ScClient.class);
		// 22:30Z on the 20th is 00:30 Berlin on the 21st.
		when(client.run(any(), anyMap())).thenReturn(chart("2026-08-20T22:30:00Z", "100"));
		RecordingStore store = new RecordingStore();

		new PriceBackfillService(client, store, BERLIN, FIXED, properties())
				.seed(List.of("X"), "3m", "EUR");

		assertThat(store.seeded.get("X")).containsOnlyKeys(LocalDate.of(2026, 8, 21));
	}

	@Test
	@DisplayName("one unreadable instrument does not cost the rest of the run")
	void oneFailureDoesNotStopTheSeed() {
		ScClient client = mock(ScClient.class);
		when(client.run(any(), anyMap()))
				.thenThrow(new BrokerException("no chart for this listing"))
				.thenReturn(chart("2026-08-21T20:59:00Z", "110"));
		RecordingStore store = new RecordingStore();

		PriceBackfillService.Seeded seeded =
				new PriceBackfillService(client, store, BERLIN, FIXED, properties())
						.seed(List.of("BAD", "GOOD"), "3m", "EUR");

		assertThat(seeded.failed()).isEqualTo(1);
		assertThat(seeded.instruments()).isEqualTo(1);
		assertThat(seeded.problems()).singleElement().asString().contains("BAD");
		assertThat(store.seeded).containsOnlyKeys("GOOD");
	}

	@Test
	@DisplayName("a rate limit stops the run rather than spending the list on refusals")
	void aRateLimitStopsTheRun() {
		ScClient client = mock(ScClient.class);
		when(client.run(any(), anyMap()))
				.thenReturn(chart("2026-08-21T20:59:00Z", "110"))
				.thenThrow(new BrokerException.RateLimited("backend rate limit exceeded"))
				.thenReturn(chart("2026-08-21T20:59:00Z", "120"));
		RecordingStore store = new RecordingStore();

		PriceBackfillService.Seeded seeded =
				new PriceBackfillService(client, store, BERLIN, FIXED, properties())
						.seed(List.of("FIRST", "LIMITED", "NEVER"), "3m", "EUR");

		// Pressing on against a refusing broker only deepens the refusal. What was written stays,
		// and a re-run resumes — which is what insert-only buys.
		assertThat(store.seeded)
				.as("the third name must never be asked for")
				.containsOnlyKeys("FIRST");
		assertThat(seeded.instruments()).isEqualTo(1);
		assertThat(seeded.failed()).isEqualTo(1);
	}

	@Test
	@DisplayName("an instrument that already holds history is not asked for at all")
	void whatWeHaveIsNotFetchedAgain() {
		ScClient client = mock(ScClient.class);
		when(client.run(any(), anyMap())).thenReturn(chart("2026-08-21T20:59:00Z", "110"));
		RecordingStore store = new RecordingStore();
		store.known.add("SEEDED");

		PriceBackfillService.Seeded seeded =
				new PriceBackfillService(client, store, BERLIN, FIXED, properties())
						.seed(List.of("SEEDED", "NEW"), "3m", "EUR");

		// The whole point: adding one watchlist name costs one chart call, not one per tracked
		// instrument — and eighty-six in a burst is what drew a refusal in the first place.
		assertThat(store.seeded).containsOnlyKeys("NEW");
		assertThat(seeded.skipped()).isEqualTo(1);
		assertThat(seeded.instruments()).isEqualTo(1);
		org.mockito.Mockito.verify(client, org.mockito.Mockito.times(1)).run(any(), anyMap());
	}

	@Test
	@DisplayName("force re-fetches what is already held, which a wider timeframe needs")
	void forceOverridesTheSkip() {
		ScClient client = mock(ScClient.class);
		when(client.run(any(), anyMap())).thenReturn(chart("2026-08-21T20:59:00Z", "110"));
		RecordingStore store = new RecordingStore();
		store.known.add("SEEDED");

		PriceBackfillService.Seeded seeded =
				new PriceBackfillService(client, store, BERLIN, FIXED, properties())
						.seed(List.of("SEEDED", "NEW"), "6m", "EUR", true);

		assertThat(store.seeded).containsOnlyKeys("SEEDED", "NEW");
		assertThat(seeded.skipped()).isZero();
	}

	@Test
	@DisplayName("a listing the broker has no more history for is not asked again")
	void aBrokerFloorIsNotRetried() {
		ScClient client = mock(ScClient.class);
		when(client.run(any(), anyMap())).thenReturn(chart("2026-08-21T20:59:00Z", "110"));
		RecordingStore store = new RecordingStore();
		// A listing that began in July: 17 days held, and a 6m request already returned 27.07 as
		// its oldest point — five months after that request reached back to. It can never satisfy
		// a six-month row count, and nothing wider will help.
		store.floors.put("YOUNG", new RecordingStore.Floor(LocalDate.of(2026, 7, 27), "6m"));

		PriceBackfillService.Seeded seeded =
				new PriceBackfillService(client, store, BERLIN, FIXED, properties())
						.seed(List.of("YOUNG"), "6m", "EUR");

		// Without the stamp this is one broker call every ten minutes, forever.
		assertThat(store.seeded).isEmpty();
		assertThat(seeded.skipped()).isEqualTo(1);
		org.mockito.Mockito.verify(client, org.mockito.Mockito.never()).run(any(), anyMap());
	}

	@Test
	@DisplayName("a floor found at 3m answers 6m too — the listing is young, not the window short")
	void aNarrowFloorAnswersAWiderRequest() {
		ScClient client = mock(ScClient.class);
		when(client.run(any(), anyMap())).thenReturn(chart("2026-08-21T20:59:00Z", "110"));
		RecordingStore store = new RecordingStore();
		// A 3m request reached back to 21.05 and came back starting 27.07. Nothing exists there,
		// so a 6m request reaching further back finds the same nothing.
		store.floors.put("YOUNG", new RecordingStore.Floor(LocalDate.of(2026, 7, 27), "3m"));

		new PriceBackfillService(client, store, BERLIN, FIXED, properties())
				.seed(List.of("YOUNG"), "6m", "EUR");

		assertThat(store.seeded).isEmpty();
		org.mockito.Mockito.verify(client, org.mockito.Mockito.never()).run(any(), anyMap());
	}

	@Test
	@DisplayName("a chart with no points is recorded, not silently asked again next tick")
	void anEmptyChartIsRecorded() {
		ScClient client = mock(ScClient.class);
		// The broker knows the ISIN but holds no history for it — a fund, a delisted name, or one
		// that listed today. Nothing to write, so without the record the next tick spends another
		// call on the same question.
		when(client.run(any(), anyMap())).thenReturn(chart());
		RecordingStore store = new RecordingStore();

		PriceBackfillService.Seeded seeded =
				new PriceBackfillService(client, store, BERLIN, FIXED, properties())
						.seed(List.of("EMPTY"), "6m", "EUR");

		assertThat(seeded.daysWritten()).as("no day is invented from an empty series").isZero();
		assertThat(store.marked)
				.as("but the asking is recorded, so the next tick knows the answer")
				.containsEntry("EMPTY", "6m");
		assertThat(seeded.failed()).as("an empty answer is not a failure").isZero();
	}

	@Test
	@DisplayName("a sparse series is not asked again at the size that already answered it")
	void aSparseSeriesIsNotAskedTwice() {
		ScClient client = mock(ScClient.class);
		when(client.run(any(), anyMap())).thenReturn(chart("2026-08-21T20:59:00Z", "110"));
		RecordingStore store = new RecordingStore();
		// Seventeen points spread across a full six months — an illiquid name the broker returns
		// few bars for. It reaches back to the window's edge, so no gap proves anything, and it
		// will never meet the row count. Only the stamp says there is nothing more to get.
		store.floors.put("SPARSE", new RecordingStore.Floor(LocalDate.of(2026, 2, 23), "6m"));

		new PriceBackfillService(client, store, BERLIN, FIXED, properties())
				.seed(List.of("SPARSE"), "6m", "EUR");

		assertThat(store.seeded).isEmpty();
		org.mockito.Mockito.verify(client, org.mockito.Mockito.never()).run(any(), anyMap());
	}

	@Test
	@DisplayName("an answer older than a month is asked again, for a gap that opened since")
	void anOldAnswerLapses() {
		ScClient client = mock(ScClient.class);
		when(client.run(any(), anyMap())).thenReturn(chart("2026-08-21T20:59:00Z", "110"));
		RecordingStore store = new RecordingStore();
		store.floors.put("RETURNED", new RecordingStore.Floor(LocalDate.of(2026, 2, 23), "6m"));
		store.askedAt = Instant.now(FIXED).minus(Duration.ofDays(31));

		new PriceBackfillService(client, store, BERLIN, FIXED, properties())
				.seed(List.of("RETURNED"), "6m", "EUR");

		assertThat(store.seeded).containsOnlyKeys("RETURNED");
		assertThat(store.marked).as("and the new answer is recorded").containsEntry("RETURNED", "6m");
	}

	@Test
	@DisplayName("a forced narrower run keeps the wider answer on record")
	void aNarrowerRunKeepsTheWiderAnswer() {
		ScClient client = mock(ScClient.class);
		when(client.run(any(), anyMap())).thenReturn(chart("2026-08-21T20:59:00Z", "110"));
		RecordingStore store = new RecordingStore();
		store.floors.put("SPARSE", new RecordingStore.Floor(LocalDate.of(2026, 2, 23), "6m"));

		new PriceBackfillService(client, store, BERLIN, FIXED, properties())
				.seed(List.of("SPARSE"), "3m", "EUR", true);

		assertThat(store.seeded).containsOnlyKeys("SPARSE");
		assertThat(store.marked).isEmpty();
	}

	@Test
	@DisplayName("a stamp on a row that only sits at the window's edge is not a floor")
	void aWindowEdgeIsNotAFloor() {
		ScClient client = mock(ScClient.class);
		when(client.run(any(), anyMap())).thenReturn(chart("2026-08-21T20:59:00Z", "110"));
		RecordingStore store = new RecordingStore();
		// 21.05 is where a 3m request starts. Coming back with exactly that is the window
		// truncating a long series, not the series running out — 6m genuinely has more.
		store.floors.put("TRUNCATED", new RecordingStore.Floor(LocalDate.of(2026, 5, 21), "3m"));

		new PriceBackfillService(client, store, BERLIN, FIXED, properties())
				.seed(List.of("TRUNCATED"), "6m", "EUR");

		assertThat(store.seeded).containsOnlyKeys("TRUNCATED");
	}

	@Test
	@DisplayName("coverage is counted in rows, so gaps are not hidden by one old date")
	void coverageCountsRows() {
		// 6m expects 183 * 5/7 = 130 trading days; at 90% that is 117.
		assertThat(PriceBackfillService.expectedRows("6m")).isEqualTo(130);
		assertThat(PriceBackfillService.expectedRows("3m")).isEqualTo(66);
	}

	@Test
	@DisplayName("an unreadable point is skipped, not written as zero")
	void unusableePointsAreSkipped() {
		ScClient client = mock(ScClient.class);
		when(client.run(any(), anyMap())).thenReturn(chart(
				"2026-08-20T20:59:00Z", "0",
				"2026-08-21T20:59:00Z", "110"));
		RecordingStore store = new RecordingStore();

		new PriceBackfillService(client, store, BERLIN, FIXED, properties())
				.seed(List.of("X"), "3m", "EUR");

		assertThat(store.seeded.get("X"))
				.as("a non-positive price is not a close")
				.containsOnlyKeys(LocalDate.of(2026, 8, 21));
	}

	@Test
	@DisplayName("an ended session stops the run at the first name and is reported")
	void anEndedSessionStopsTheRun() {
		ScClient client = mock(ScClient.class);
		when(client.run(any(), anyMap())).thenThrow(new BrokerException.SessionExpired());
		SessionIngestService session = mock(SessionIngestService.class);
		LiveSettings settings = mock(LiveSettings.class);
		when(settings.get(PriceProperties.class)).thenReturn(properties());

		PriceBackfillService.Seeded seeded = new PriceBackfillService(client, new RecordingStore(), BERLIN, FIXED,
				settings, session, mock(RateLimitBreakerService.class)).seed(List.of("A", "B", "C"), "3m", "EUR", true);

		assertThat(seeded.failed()).isEqualTo(1);
		verify(client, times(1)).run(any(), anyMap());
		verify(session).refused(any(BrokerException.SessionExpired.class));
	}

	@Test
	@DisplayName("a rate limit starts the shared pause; the pause's own refusal does not extend it")
	void aRateLimitStartsThePause() {
		ScClient client = mock(ScClient.class);
		when(client.run(any(), anyMap())).thenThrow(new BrokerException.RateLimited("slow down"),
				new BrokerException.Paused("still pausing"));
		LiveSettings settings = mock(LiveSettings.class);
		when(settings.get(PriceProperties.class)).thenReturn(properties());
		RateLimitBreakerService breaker = mock(RateLimitBreakerService.class);
		PriceBackfillService backfill = new PriceBackfillService(client, new RecordingStore(), BERLIN, FIXED,
				settings, mock(SessionIngestService.class), breaker);

		backfill.seed(List.of("A"), "3m", "EUR", true);
		backfill.seed(List.of("A"), "3m", "EUR", true);

		verify(breaker, times(1)).trip();
	}

	@Test
	@DisplayName("a name with no chart is not topped up again that day, and nothing is sent during the pause")
	void aChartlessNameAndAPauseCostNoCall() {
		ScClient client = mock(ScClient.class);
		when(client.run(any(), anyMap())).thenThrow(new BrokerException("no chart"));
		LiveSettings settings = mock(LiveSettings.class);
		when(settings.get(PriceProperties.class)).thenReturn(properties());
		RateLimitBreakerService breaker = new RateLimitBreakerService(Duration.ofMinutes(15), FIXED);
		PriceBackfillService backfill = new PriceBackfillService(client, new RecordingStore(), BERLIN, FIXED,
				settings, mock(SessionIngestService.class), breaker);

		assertThat(backfill.needing(List.of("GONE"), "3m")).containsExactly("GONE");
		backfill.seed(List.of("GONE"), "3m", "EUR", true);
		assertThat(backfill.needing(List.of("GONE"), "3m")).isEmpty();

		breaker.trip();
		assertThat(backfill.seed(List.of("A"), "3m", "EUR", true).problems()).singleElement().asString()
				.contains("not sent");
		verify(client, times(1)).run(any(), anyMap());
	}
}
