package capital.scalable.agent.console;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Date;
import java.util.List;

import org.bson.Document;
import org.bson.types.Decimal128;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("the console lists the stored transactions, every kind, filtered and paged")
class ConsoleTransactionsTest extends ConsoleIT {

	private static final String COLLECTION = "broker_transactions";

	private static final List<String> IDS = List.of("tx-buy", "tx-sell", "tx-dep", "tx-div", "tx-lot", "tx-out", "tx-part-buy", "tx-part-sell");

	@Autowired
	private MongoTemplate mongo;

	@BeforeEach
	void seedAndSignIn() throws Exception {
		var collection = this.mongo.getCollection(COLLECTION);
		collection.insertMany(List.of(
				row("tx-buy", "2026-11-02T09:00:00Z", "SECURITY", "BUY", "Apple Inc.", "US0378331005", "-1234.5", "3"),
				row("tx-sell", "2026-11-03T09:00:00Z", "SECURITY", "SELL", "Nvidia", "US67066G1040", "500", "1")
						.append("averagePrice", new Decimal128(new BigDecimal("527.3705")))
						.append("taxTotal", new Decimal128(new BigDecimal("26.38")))
						.append("capitalGainsTax", new Decimal128(new BigDecimal("25.00")))
						.append("solidarityTax", new Decimal128(new BigDecimal("1.38")))
						.append("feeTotal", new Decimal128(new BigDecimal("0.99"))),
				row("tx-dep", "2026-11-04T09:00:00Z", "CASH", "DEPOSIT", "Deposit", null, "1000", null),
				row("tx-div", "2026-11-05T09:00:00Z", "CASH", "DISTRIBUTION", "Apple Inc.", null, "12.34", null)
						.append("relatedIsin", "US0378331005").append("taxAmount", new Decimal128(new BigDecimal("3.17")))));
		signIn();
	}

	@AfterEach
	void clear() {
		this.mongo.getCollection(COLLECTION).deleteMany(new Document("_id", new Document("$in", IDS)));
	}

	private static Document row(String id, String at, String type, String kind, String name, String isin,
			String amount, String quantity) {
		Document document = new Document("_id", id).append("occurredAt", Date.from(Instant.parse(at)))
				.append("type", type).append("kind", kind).append("status", "SETTLED").append("name", name)
				.append("currency", "EUR").append("cancelled", false).append("amount", new Decimal128(new BigDecimal(amount)));
		if (isin != null) {
			document.append("isin", isin);
		}
		if (quantity != null) {
			document.append("quantity", new Decimal128(new BigDecimal(quantity)));
		}
		return document;
	}

	private String page(String query) throws Exception {
		return get(CONSOLE_PORT, "/console/api/transactions" + query, false).body();
	}

	@Test
	@DisplayName("every kind is listed newest first, with stored figures and the kinds to filter by")
	void listsEveryKind() throws Exception {
		String all = page("");

		assertThat(all).contains("\"shownFrom\":1,\"shownTo\":4", "−1.234,50 €", "+500,00 €", "+1.000,00 €", "+12,34 €",
				"\"tax\":\"3,17 €\"", "\"tax\":\"26,38 €\"", "KapESt 25,00 € · Soli 1,38 €", "\"fee\":\"0,99 €\"", "📈 Buy",
				"💵 Dividend", "\"quantity\":\"3\"",
				"\"price\":\"527,3705 €\"", "\"price\":\"\"");
		assertThat(all.indexOf("+12,34 €")).as("newest first").isLessThan(all.indexOf("−1.234,50 €"));
	}

	@Test
	@DisplayName("a sale the stored purchases cover shows its gain, after tax and before it; one they do not shows none")
	void saleShowsItsGain() throws Exception {
		// Two units bought for 100, one sold for 60 settled after 5 tax: cost 50, gain 10 (20 %), 15 before tax.
		this.mongo.getCollection(COLLECTION).insertMany(List.of(
				row("tx-lot", "2026-10-01T09:00:00Z", "SECURITY", "BUY", "Tesla", "US88160R1014", "-100", "2"),
				row("tx-out", "2026-10-02T09:00:00Z", "SECURITY", "SELL", "Tesla", "US88160R1014", "60", "1")
						.append("enrichedAt", new Date())
						.append("taxTotal", new Decimal128(new BigDecimal("5")))));

		String tesla = page("?q=US88160R1014");
		assertThat(tesla).contains("+10,00 €", "+20,0 %", "+15,00 €");

		assertThat(page("?q=US67066G1040")).as("a sale with no purchase behind it").contains("\"gain\":\"\"");
	}

	@Test
	@DisplayName("a sale the purchases cover only in part shows the gain of those units, and says so")
	void partlyCoveredSale() throws Exception {
		// Three units bought for 300, seven sold for 770: the three cost 300 and fetched 330, the other four have no basis.
		this.mongo.getCollection(COLLECTION).insertMany(List.of(
				row("tx-part-buy", "2026-10-01T09:00:00Z", "SECURITY", "BUY", "Anthropic", "US03703U1079", "-300", "3"),
				row("tx-part-sell", "2026-10-02T09:00:00Z", "SECURITY", "SELL", "Anthropic", "US03703U1079", "770", "7")
						.append("enrichedAt", new Date())
						.append("capitalGainsTax", new Decimal128(new BigDecimal("-14")))
						.append("taxTotal", new Decimal128(new BigDecimal("-14")))));

		assertThat(page("?q=US03703U1079")).contains("+30,00 €", "On 3 of 7 units",
				"\"tax\":\"−14,00 €\"", "KapESt −14,00 €")
				.contains("\"gainBeforeTax\":\"\"");
	}

	@Test
	@DisplayName("the page carries when the transactions read last succeeded, for its timer")
	void showsTheLastSync() throws Exception {
		this.mongo.getCollection("ingest_state").replaceOne(new Document("_id", "TRANSACTIONS"),
				new Document("_id", "TRANSACTIONS").append("lastSuccess",
						Date.from(Instant.parse("2026-11-05T10:00:00Z"))),
				new com.mongodb.client.model.ReplaceOptions().upsert(true));

		assertThat(page("")).contains("\"synced\":\"2026-11-05T10:00:00Z\"");
	}

	@Test
	@DisplayName("a report carries when what it is built from was last read, the older read where it needs both")
	void reportsShowTheLastSync() throws Exception {
		for (String[] state : new String[][] { { "TRANSACTIONS", "2026-11-05T10:00:00Z" },
				{ "SNAPSHOT", "2026-11-05T09:00:00Z" } }) {
			this.mongo.getCollection("ingest_state").replaceOne(new Document("_id", state[0]),
					new Document("_id", state[0]).append("lastSuccess", Date.from(Instant.parse(state[1]))),
					new com.mongodb.client.model.ReplaceOptions().upsert(true));
		}

		assertThat(report("volume")).contains("\"title\":\"Trading volume\"", "\"blocks\":[",
				"\"synced\":\"2026-11-05T10:00:00Z\"");
		assertThat(report("projection")).contains("\"synced\":\"2026-11-05T09:00:00Z\"");
		assertThat(report("alerts")).contains("\"synced\":\"\"");
		assertThat(report("alerts?day=2026-11-05")).as("an earlier day of the journal").contains("Thu 05 Nov 2026");
	}

	private String report(String page) throws Exception {
		return get(CONSOLE_PORT, "/console/api/reports/" + page, false).body();
	}

	@Test
	@DisplayName("filters narrow by kind, money in or out, name or ISIN, and dates")
	void filters() throws Exception {
		assertThat(page("?kind=BUY")).contains("\"total\":1,", "Apple Inc.").doesNotContain("+500,00 €");
		assertThat(page("?flow=debit")).contains("\"total\":1,", "−1.234,50 €");
		assertThat(page("?flow=credit")).contains("\"total\":3,").doesNotContain("−1.234,50 €");
		assertThat(page("?q=US0378331005")).contains("\"total\":2,");
		assertThat(page("?from=2026-11-03&to=2026-11-04")).contains("\"total\":2,", "+500,00 €", "+1.000,00 €");
		assertThat(page("?kind=NOPE&q=" + "x".repeat(200))).contains("\"days\":[]", "\"filtered\":true");
		assertThat(page("?page=99")).as("past the end, the last page").contains("\"total\":4,");
	}

	@Test
	@DisplayName("the page is behind the sign-in")
	void needsSignIn() throws Exception {
		this.browser = Browser.fresh();
		assertThat(get(CONSOLE_PORT, "/console/transactions", false).statusCode()).isEqualTo(302);
	}
}
