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

	private static final List<String> IDS = List.of("tx-buy", "tx-sell", "tx-dep", "tx-div");

	@Autowired
	private MongoTemplate mongo;

	@BeforeEach
	void seedAndSignIn() throws Exception {
		var collection = this.mongo.getCollection(COLLECTION);
		collection.insertMany(List.of(
				row("tx-buy", "2026-11-02T09:00:00Z", "SECURITY", "BUY", "Apple Inc.", "US0378331005", "-1234.5", "3"),
				row("tx-sell", "2026-11-03T09:00:00Z", "SECURITY", "SELL", "Nvidia", "US67066G1040", "500", "1")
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
				.append("currency", "EUR").append("amount", new Decimal128(new BigDecimal(amount)));
		if (isin != null) {
			document.append("isin", isin);
		}
		if (quantity != null) {
			document.append("quantity", new Decimal128(new BigDecimal(quantity)));
		}
		return document;
	}

	private String page(String query) throws Exception {
		return get(CONSOLE_PORT, "/console/transactions" + query, false).body();
	}

	@Test
	@DisplayName("every kind is listed newest first, with stored figures and the kinds to filter by")
	void listsEveryKind() throws Exception {
		String all = page("");

		assertThat(all).contains("1–4 of 4", "−1.234,50 €", "+500,00 €", "+1.000,00 €", "+12,34 €",
				"<b>3,17 €</b>", "<b>26,38 €</b>", "KapESt 25,00 € · Soli 1,38 €", "<b>0,99 €</b>", "🛒 Buy",
				"💵 Dividend", "3 units");
		assertThat(all.indexOf("+12,34 €")).as("newest first").isLessThan(all.indexOf("−1.234,50 €"));
	}

	@Test
	@DisplayName("filters narrow by kind, money in or out, name or ISIN, and dates")
	void filters() throws Exception {
		assertThat(page("?kind=BUY")).contains("1–1 of 1", "Apple Inc.").doesNotContain("+500,00 €");
		assertThat(page("?flow=debit")).contains("1–1 of 1", "−1.234,50 €");
		assertThat(page("?flow=credit")).contains("1–3 of 3").doesNotContain("−1.234,50 €");
		assertThat(page("?q=US0378331005")).contains("1–2 of 2");
		assertThat(page("?from=2026-11-03&to=2026-11-04")).contains("1–2 of 2", "+500,00 €", "+1.000,00 €");
		assertThat(page("?kind=NOPE&q=" + "x".repeat(200))).contains("No transaction matches");
		assertThat(page("?page=99")).as("past the end, the last page").contains("1–4 of 4");
	}

	@Test
	@DisplayName("the page is behind the sign-in")
	void needsSignIn() throws Exception {
		this.browser = Browser.fresh();
		assertThat(get(CONSOLE_PORT, "/console/transactions", false).statusCode()).isEqualTo(302);
	}
}
