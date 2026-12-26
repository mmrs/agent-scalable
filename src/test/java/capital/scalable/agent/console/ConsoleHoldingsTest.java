package capital.scalable.agent.console;

import capital.scalable.agent.portfolio.service.SnapshotStoreService;
import capital.scalable.agent.portfolio.service.PositionCaptureService;
import capital.scalable.agent.portfolio.repository.PositionRepository;
import capital.scalable.agent.portfolio.model.StoredSnapshot;
import capital.scalable.agent.portfolio.entity.PortfolioSnapshotEntity;
import capital.scalable.agent.holdings.service.HoldingsBrowserService;
import capital.scalable.agent.engine.model.Holding;
import java.util.Set;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.bson.Document;
import org.bson.types.Decimal128;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;

import capital.scalable.agent.market.model.ReportTime;
import capital.scalable.agent.market.repository.EarningsCalendarRepository;
import capital.scalable.agent.portfolio.repository.PriceHistoryRepository;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("the console lists priced instruments as holding or watch, and shows one's history and report dates")
class ConsoleHoldingsTest extends ConsoleIT {

	private static final String HELD = "ZZ0000000011";

	private static final String WATCHED = "ZZ0000000022";

	private static final String UNPRICED = "ZZ0000000033";

	private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd MMM yyyy", Locale.ENGLISH);

	@Autowired
	private MongoTemplate mongo;

	@Autowired
	private PriceHistoryRepository prices;

	@Autowired
	private EarningsCalendarRepository calendar;

	@Autowired
	private PositionRepository positions;

	@Autowired
	private SnapshotStoreService snapshots;

	private final LocalDate today = LocalDate.now(ZoneOffset.UTC);

	@Autowired
	private HoldingsBrowserService browser;

	@BeforeEach
	void seedAndSignIn() throws Exception {
		clear();
		// What another test's portfolio read left would decide who is held and watched here.
		this.positions.deleteAll();
		this.mongo.dropCollection(PortfolioSnapshotEntity.class);
		this.mongo.getCollection("instruments").insertMany(List.of(
				new Document("_id", HELD).append("name", "Holdco Inc.").append("financeSymbol", "HLD"),
				new Document("_id", WATCHED).append("name", "Watchco Inc.").append("financeSymbol", "WCH")));
		this.mongo.getCollection("broker_transactions").insertOne(new Document("_id", "hold-buy")
				.append("occurredAt", Date.from(Instant.parse("2026-09-01T09:00:00Z"))).append("type", "SECURITY")
				.append("kind", "BUY").append("status", "SETTLED").append("cancelled", false).append("isin", HELD)
				.append("quantity", new Decimal128(new BigDecimal("3"))));
		this.prices.seed(HELD, Map.of(LocalDate.of(2026, 9, 1), new BigDecimal("181.2"),
				LocalDate.of(2026, 9, 2), new BigDecimal("183.55")), "USD", Instant.now(), "1y");
		this.prices.seed(WATCHED, Map.of(LocalDate.of(2026, 9, 1), new BigDecimal("10")), "USD", Instant.now(), "1y");
		this.calendar.upsert(List.of(
				new EarningsCalendarRepository.Entry("HLD", HELD, "Holdco Inc.", this.today.minusDays(10),
						new BigDecimal("1.25"), new BigDecimal("1.40"), ReportTime.AFTER_CLOSE, Instant.now()),
				new EarningsCalendarRepository.Entry("HLD", HELD, "Holdco Inc.", this.today.plusDays(30),
						new BigDecimal("1.50"), null, ReportTime.UNKNOWN, Instant.now())));
		this.mongo.getCollection("ingest_state").replaceOne(new Document("_id", "SNAPSHOT"),
				new Document("_id", "SNAPSHOT").append("lastSuccess", Date.from(Instant.parse("2026-11-05T10:00:00Z"))),
				new com.mongodb.client.model.ReplaceOptions().upsert(true));
		signIn();
	}

	@AfterEach
	void clear() {
		this.mongo.getCollection("instruments")
				.deleteMany(new Document("_id", new Document("$in", List.of(HELD, WATCHED, UNPRICED))));
		this.mongo.getCollection("broker_transactions").deleteMany(new Document("_id", "hold-buy"));
		this.mongo.getCollection("price_history").deleteMany(new Document("isin", new Document("$in", List.of(HELD, WATCHED))));
		this.mongo.getCollection("earnings_calendar").deleteMany(new Document("isin", new Document("$in", List.of(HELD, WATCHED))));
	}

	/** The list endpoint's JSON: the page itself is a shell that fetches it. */
	private String api() throws Exception {
		return get(CONSOLE_PORT, "/console/api/holdings", false).body();
	}

	@Test
	@DisplayName("the list tags a name with open units a holding and a priced name never bought a watch")
	void listTagsHoldingAndWatch() throws Exception {
		String all = api();

		assertThat(all).contains("Holdco Inc.", "Watchco Inc.");
		assertThat(all.indexOf("Holdco Inc.")).as("holdings first").isLessThan(all.indexOf("Watchco Inc."));
		assertThat(all).as("each row carries its newest stored price and its day").contains("183.55 USD", "02 Sep", "10.00 USD");
		assertThat(all).contains("\"tagClass\":\"holding\"", "\"tagClass\":\"watch\"", "\"synced\":\"2026-11-05T10:00:00Z\"");
	}

	@Test
	@DisplayName("a sibling listing sharing a held name's symbol stays a watch, not a holding")
	void siblingListingIsNotHeld() throws Exception {
		String ordinary = "ZZ0000000033";
		String adr = "ZZ0000000044";
		var kept = this.calendar.readRefresh();
		try {
			this.mongo.getCollection("instruments").insertMany(List.of(
					new Document("_id", ordinary).append("name", "Shareco").append("financeSymbol", "SHR"),
					new Document("_id", adr).append("name", "Shareco ADR").append("financeSymbol", "SHR")));
			this.mongo.getCollection("broker_transactions").insertOne(new Document("_id", "share-buy")
					.append("occurredAt", Date.from(Instant.parse("2026-09-01T09:00:00Z"))).append("type", "SECURITY")
					.append("kind", "BUY").append("status", "SETTLED").append("cancelled", false).append("isin", ordinary)
					.append("quantity", new Decimal128(new BigDecimal("2"))));
			this.prices.seed(ordinary, Map.of(LocalDate.of(2026, 9, 1), new BigDecimal("5")), "EUR", Instant.now(), "1y");
			this.prices.seed(adr, Map.of(LocalDate.of(2026, 9, 1), new BigDecimal("6")), "USD", Instant.now(), "1y");
			this.calendar.writeRefresh(new EarningsCalendarRepository.Refresh(Instant.now(), 1, 0, List.of(),
					List.of("SHR"), today.plusDays(30), List.of(), List.of("SHR")));

			assertThat(get(CONSOLE_PORT, "/console/api/holdings/" + ordinary, false).body())
					.contains("\"tagClass\":\"holding\"");
			assertThat(get(CONSOLE_PORT, "/console/api/holdings/" + adr, false).body())
					.contains("\"tagClass\":\"watch\"");
		}
		finally {
			this.mongo.getCollection("instruments").deleteMany(new Document("_id", new Document("$in", List.of(ordinary, adr))));
			this.mongo.getCollection("broker_transactions").deleteMany(new Document("_id", "share-buy"));
			this.mongo.getCollection("price_history").deleteMany(new Document("isin", new Document("$in", List.of(ordinary, adr))));
			kept.ifPresent(this.calendar::writeRefresh);
		}
	}

	@Test
	@DisplayName("each row carries the keys the page sorts gains on")
	void listIsSortable() throws Exception {
		assertThat(api()).as("a row with no cost carries no gain key, so it sorts last")
				.contains("\"gainSortValue\":\"\"").doesNotContainPattern("\"gain(Percent)?SortValue\":\"[-0-9]");
	}

	@Test
	@DisplayName("a popup's data carries the stored closes, marked close only, the report days and both report dates")
	void detailCarriesHistoryAndReports() throws Exception {
		String detail = get(CONSOLE_PORT, "/console/api/holdings/" + HELD, false).body();

		assertThat(detail).contains("Holdco Inc.", "\"181.20\"", "\"183.55\"", "close only", "2026-09-02",
				"\"tagClass\":\"holding\"", this.today.minusDays(10).toString(), this.today.plusDays(30).toString(),
				DAY.format(this.today.minusDays(10)), DAY.format(this.today.plusDays(30)),
				"EPS estimate 1.25", "actual 1.40", "Reported", "after the close",
				"\"estimate\":\"1.50\",\"actual\":\"\"");
	}

	@Test
	@DisplayName("an unknown ISIN answers not found, and a logo no report has cached answers empty, not as an error")
	void unknownThingsAreNotFound() throws Exception {
		assertThat(get(CONSOLE_PORT, "/console/api/holdings/NOPE", false).statusCode()).isEqualTo(404);
		assertThat(get(CONSOLE_PORT, "/console/holdings/logo?isin=" + HELD, false).statusCode()).isEqualTo(204);
	}

	@Test
	@DisplayName("an instrument the table has no name for takes its trade's name, else its calendar entry's")
	void nameComesFromTheStores() throws Exception {
		this.mongo.getCollection("instruments").updateMany(new Document("_id", new Document("$in", List.of(HELD, WATCHED))),
				new Document("$unset", new Document("name", "")));
		this.mongo.getCollection("broker_transactions").updateOne(new Document("_id", "hold-buy"),
				new Document("$set", new Document("name", "Holdco from trades")));
		this.calendar.upsert(List.of(new EarningsCalendarRepository.Entry("WCH", WATCHED, "Watchco from calendar",
				this.today.plusDays(5), null, null, ReportTime.UNKNOWN, Instant.now())));

		assertThat(api()).contains("Holdco from trades", "Watchco from calendar");
	}

	@Test
	@DisplayName("the broker's own list decides who is held and watched, not old trades and prices")
	void theStoredReadDecides() throws Exception {
		Holding other = new Holding("ZZ0000000055", "Other", "OTH", BigDecimal.ONE, BigDecimal.TEN, BigDecimal.ONE, "EUR");
		new PositionCaptureService(this.positions).capture(List.of(other), Set.of(), true, Instant.now());
		this.snapshots.replace(new StoredSnapshot(Instant.now(), "EUR", List.of(other), List.of(), null, null,
				List.of(), List.of(), 0));
		try {
			assertThat(api()).as("units left over by a split are not a position").contains("Holdco Inc.", "\"tagClass\":\"sold\"")
					.as("off the watchlist").doesNotContain("Watchco Inc.");
			assertThat(get(CONSOLE_PORT, "/console/api/holdings/" + WATCHED, false).body())
					.as("an old brief still links to it").contains("Watchco Inc.");
		}
		finally {
			this.positions.deleteAll();
			this.mongo.dropCollection(PortfolioSnapshotEntity.class);
		}
	}

	@Test
	@DisplayName("the short charts read each cycle's price, thinned over a week; a day may be part covered, a longer span not")
	void onlyADayMayBePartCovered() throws Exception {
		Instant newest = Instant.parse("2026-11-05T10:04:00Z");
		var ticks = this.mongo.getCollection("price_ticks");
		var hours = this.mongo.getCollection("price_hours");
		ticks.drop();
		hours.drop();
		try {
			String url = "/console/api/holdings/" + HELD + "/ticks";
			ticks.insertOne(tick(newest, "105"));
			assertThat(get(CONSOLE_PORT, url, false).body()).as("one price draws no line").isEqualTo("[]");
			for (var tick : Map.of(newest.minusSeconds(60), "104", newest.minusSeconds(120), "103").entrySet()) {
				ticks.insertOne(tick(tick.getKey(), tick.getValue()));
			}
			assertThat(get(CONSOLE_PORT, url, false).body()).as("what there is of the day")
					.contains("103.00", "104.00", "105.00");
			assertThat(get(CONSOLE_PORT, url + "?span=WEEK", false).body()).as("a week is not covered yet").isEqualTo("[]");

			ticks.insertOne(tick(newest.minusSeconds(8 * 86_400), "90"));
			assertThat(get(CONSOLE_PORT, url, false).body()).contains("90.00", "103.00", "104.00", "105.00");
			assertThat(get(CONSOLE_PORT, url + "?span=WEEK", false).body())
					.contains("90.00", "105.00").doesNotContain("103.00", "104.00");
			assertThat(get(CONSOLE_PORT, url + "?span=MONTH", false).body()).as("no hours kept yet").isEqualTo("[]");
			hours.insertMany(List.of(tick(newest.minusSeconds(32 * 86_400), "70"), tick(newest, "105")));
			assertThat(get(CONSOLE_PORT, url + "?span=MONTH", false).body()).contains("70.00", "105.00")
					.doesNotContain("90.00");
			assertThat(get(CONSOLE_PORT, "/console/api/holdings/ZZ9999999999/ticks", false).statusCode()).isEqualTo(404);
		}
		finally {
			ticks.drop();
			hours.drop();
		}
	}

	private static Document tick(Instant at, String price) {
		return new Document("_id", at.toString()).append("at", Date.from(at))
				.append("prices", new Document(HELD, new Decimal128(new BigDecimal(price))));
	}

	@Test
	@DisplayName("an instrument is named before any price of it is stored")
	void namesNeedNoPrice() {
		this.mongo.getCollection("instruments").insertOne(new Document("_id", UNPRICED)
				.append("name", "Unpriced Inc.").append("financeSymbol", "UNP"));

		assertThat(this.browser.names()).containsEntry(UNPRICED, "Unpriced Inc.").containsEntry(HELD, "Holdco Inc.");
	}
}
