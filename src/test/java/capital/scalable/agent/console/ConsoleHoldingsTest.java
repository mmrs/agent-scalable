package capital.scalable.agent.console;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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

	private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd MMM yyyy", Locale.ENGLISH);

	@Autowired
	private MongoTemplate mongo;

	@Autowired
	private PriceHistoryRepository prices;

	@Autowired
	private EarningsCalendarRepository calendar;

	private final LocalDate today = LocalDate.now(ZoneOffset.UTC);

	@BeforeEach
	void seedAndSignIn() throws Exception {
		clear();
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
		signIn();
	}

	@AfterEach
	void clear() {
		this.mongo.getCollection("instruments").deleteMany(new Document("_id", new Document("$in", List.of(HELD, WATCHED))));
		this.mongo.getCollection("broker_transactions").deleteMany(new Document("_id", "hold-buy"));
		this.mongo.getCollection("price_history").deleteMany(new Document("isin", new Document("$in", List.of(HELD, WATCHED))));
		this.mongo.getCollection("earnings_calendar").deleteMany(new Document("isin", new Document("$in", List.of(HELD, WATCHED))));
	}

	/** The ISINs of our two rows that arrive hidden. */
	private static List<String> hidden(String page) {
		List<String> found = new ArrayList<>();
		Matcher row = Pattern.compile("<li[^>]*>").matcher(page);
		while (row.find()) {
			for (String isin : List.of(HELD, WATCHED)) {
				if (row.group().contains(isin.toLowerCase(Locale.ROOT)) && row.group().contains("hidden")) {
					found.add(isin);
				}
			}
		}
		return found;
	}

	private String page(String query) throws Exception {
		return get(CONSOLE_PORT, "/console/holdings" + query, false).body();
	}

	@Test
	@DisplayName("the list tags a name with open units a holding and a priced name never bought a watch")
	void listTagsHoldingAndWatch() throws Exception {
		String all = page("");

		assertThat(all).contains("Holdings &amp; Watchlist", "Holdco Inc.", "Watchco Inc.")
				.doesNotContain("&amp;amp;");
		assertThat(all.indexOf("Holdco Inc.")).as("holdings first").isLessThan(all.indexOf("Watchco Inc."));
		assertThat(all).as("each row carries its newest stored price and its day").contains("183.55 USD", "02 Sep", "10.00 USD");
		// Every row is sent so the page can filter as it is typed in; a filtered-out one arrives hidden.
		assertThat(hidden(page("?tag=WATCH"))).containsExactly(HELD);
		assertThat(hidden(page("?q=hld"))).as("the symbol searches too").containsExactly(WATCHED);
		assertThat(hidden(all)).isEmpty();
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

			assertThat(get(CONSOLE_PORT, "/console/holdings/detail?isin=" + ordinary, false).body())
					.contains("\"tagClass\":\"holding\"");
			assertThat(get(CONSOLE_PORT, "/console/holdings/detail?isin=" + adr, false).body())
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
	@DisplayName("the list offers Name, Gain % and Gain as sorts, and each row carries the keys they sort on")
	void listIsSortable() throws Exception {
		String all = page("");

		assertThat(all).contains("id=\"hw-sort\"", "value=\"name\"", "value=\"gainpct\"", "value=\"gain\"",
				"data-name=\"holdco inc.\"", "data-name=\"watchco inc.\"");
		assertThat(all).as("a row with no cost carries no gain key, so it sorts last")
				.doesNotContainPattern("data-gain(pct)?=\"[-0-9]");
	}

	@Test
	@DisplayName("a popup's data carries the stored closes, marked close only, the report days and both report dates")
	void detailCarriesHistoryAndReports() throws Exception {
		String detail = get(CONSOLE_PORT, "/console/holdings/detail?isin=" + HELD, false).body();

		assertThat(detail).contains("Holdco Inc.", "\"181.20\"", "\"183.55\"", "close only", "2026-09-02",
				"\"tagClass\":\"holding\"", this.today.minusDays(10).toString(), this.today.plusDays(30).toString(),
				DAY.format(this.today.minusDays(10)), DAY.format(this.today.plusDays(30)),
				"EPS estimate 1.25", "actual 1.40", "Reported", "after the close",
				"\"estimate\":\"1.50\",\"actual\":\"\"");
	}

	@Test
	@DisplayName("a link with an ISIN opens that instrument's popup on arrival, and the page never leaves the list")
	void linkOpensThePopup() throws Exception {
		String page = page("?isin=" + HELD);

		assertThat(page).contains("data-open=\"" + HELD + "\"", "<dialog", "Holdco Inc.");
		assertThat(page("?isin=NOPE")).as("an unknown ISIN opens nothing").doesNotContain("data-open=\"NOPE\"");
	}

	@Test
	@DisplayName("an unknown ISIN, or a logo no report has cached, answers not found instead of failing")
	void unknownThingsAreNotFound() throws Exception {
		assertThat(get(CONSOLE_PORT, "/console/holdings/detail?isin=NOPE", false).statusCode()).isEqualTo(404);
		assertThat(get(CONSOLE_PORT, "/console/holdings/logo?isin=" + HELD, false).statusCode()).isEqualTo(404);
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

		assertThat(page("")).contains("Holdco from trades", "Watchco from calendar");
	}
}
