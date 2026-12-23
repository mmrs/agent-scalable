package capital.scalable.agent.migration;

import java.util.ArrayList;
import java.util.List;

import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.MongoBackedIT;
import capital.scalable.agent.chat.entity.ChatAuditEntity;
import capital.scalable.agent.broker.entity.CachedTransaction;
import capital.scalable.agent.income.entity.CachedIncomeEntity;
import capital.scalable.agent.config.AgentProperties;
import capital.scalable.agent.config.ChatProperties;
import capital.scalable.agent.config.EarningsProperties;
import capital.scalable.agent.market.entity.EarningsCalendarEntity;
import capital.scalable.agent.reports.entity.AlertJournalEntity;
import capital.scalable.agent.usage.entity.UsageEventEntity;

import org.springframework.beans.factory.annotation.Autowired;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * The migration path against a real database: {@code M001} resolves {@link UsageEventEntity}'s
 * annotations — including the TTL window read from configuration through the placeholder — and
 * applies them.
 *
 * <p>A full context is booted because that resolution needs the property environment; a
 * hand-built {@code MongoTemplate} would silently skip the placeholder and pass wrongly.
 *
 * <p>{@code mongock.enabled} is false under test, so the runner itself does not fire here; the
 * migration is exercised directly, which also proves a migration is an ordinary object with no
 * hidden runner dependency.
 */
@DisplayName("schema migrations")
class SchemaChangelogTest extends MongoBackedIT {

	@Autowired
	private AgentProperties properties;

	@Autowired
	private ChatProperties chat;

	@Autowired
	private EarningsProperties earnings;

	@Autowired
	private capital.scalable.agent.config.repository.InstrumentDocumentRepository instrumentDocuments;

	@Autowired
	private capital.scalable.agent.config.InstrumentSettings instruments;

	@Autowired
	private java.time.Clock clock;

	@BeforeEach
	void startFromNoIndexes() {
		// The base wipes documents; index state is this class's subject, so it goes further.
		this.mongo.getDb().drop();
	}

	private List<Document> indexes(String collection) {
		return this.mongo.getCollection(collection).listIndexes().into(new ArrayList<>());
	}

	@Test
	@DisplayName("M001 applies the entity's declared indexes, TTL window from configuration")
	void m001AppliesUsageEventIndexes() {
		new M001UsageEventsIndexes(this.mongo).changeSet();

		List<Document> indexes = indexes("usage_events");
		assertThat(indexes).anySatisfy(index -> {
			assertThat(index.getString("name")).isEqualTo("usage_events_ttl");
			assertThat(index.get("expireAfterSeconds", Number.class).longValue())
					.as("the placeholder must resolve agent.usage.retention, not a literal")
					.isEqualTo(this.properties.usage().retention().toSeconds());
		});
		assertThat(indexes).anySatisfy(index ->
				assertThat(index.getString("name")).isEqualTo("usage_events_day_kind"));
	}

	@Test
	@DisplayName("M005 bounds the chat transcript, TTL window from configuration")
	void m005AppliesChatAuditTtl() {
		new M005ChatAuditIndexes(this.mongo).changeSet();

		// The window is the whole argument for holding a real account's questions off the machine,
		// so it has to be the configured one and not a literal that drifted from it.
		assertThat(indexes(ChatAuditEntity.COLLECTION)).anySatisfy(index -> {
			assertThat(index.getString("name")).isEqualTo("chat_audit_ttl");
			assertThat(index.get("expireAfterSeconds", Number.class).longValue())
					.isEqualTo(this.chat.auditRetention().toSeconds());
		});
	}

	@Test
	@DisplayName("the alert journal is indexed on the field its query sorts by, and bounded")
	void alertJournalIsIndexedAndBounded() {
		// One index serves both: the page's sort by time, and the retention window.
		new M006AlertJournalIndexes(this.mongo).changeSet();

		assertThat(indexes(AlertJournalEntity.COLLECTION)).anySatisfy(index -> {
			assertThat(index.getString("name")).isEqualTo("alert_journal_ttl");
			assertThat(index.get("expireAfterSeconds", Number.class).longValue())
					.isEqualTo(this.properties.reports().journalRetention().toSeconds());
		});
	}

	@Test
	@DisplayName("M007 replaces the journal's pre-TTL index rather than leaving both")
	void m007ReplacesTheUnboundedIndex() {
		// The deployed database already carried the plain index, and a live one cannot be
		// re-created with different options — so it has to go before the TTL index arrives.
		this.mongo.indexOps(AlertJournalEntity.class)
				.createIndex(new org.springframework.data.mongodb.core.index.Index()
						.on("at", org.springframework.data.domain.Sort.Direction.DESC)
						.named("alert_journal_at"));

		new M007AlertJournalTtl(this.mongo).changeSet();

		assertThat(indexes(AlertJournalEntity.COLLECTION))
				.as("the superseded index must not survive beside its replacement")
				.noneSatisfy(index -> assertThat(index.getString("name")).isEqualTo("alert_journal_at"));
		assertThat(indexes(AlertJournalEntity.COLLECTION)).anySatisfy(index ->
				assertThat(index.getString("name")).isEqualTo("alert_journal_ttl"));
	}

	@Test
	@DisplayName("M007 on a database that never had the old index still installs the TTL")
	void m007IsSafeOnAFreshDatabase() {
		new M007AlertJournalTtl(this.mongo).changeSet();

		assertThat(indexes(AlertJournalEntity.COLLECTION)).anySatisfy(index ->
				assertThat(index.getString("name")).isEqualTo("alert_journal_ttl"));
	}

	@Test
	@DisplayName("M022 indexes the journal's day, which is what a day's report selects on")
	void m022IndexesTheDay() {
		// Without it the day's report is a full scan of a year of sections, every half hour —
		// and invisible, because the query returns the same rows either way.
		new M007AlertJournalTtl(this.mongo).changeSet();

		new M022AlertJournalDayIndex(this.mongo).changeSet();

		assertThat(indexes(AlertJournalEntity.COLLECTION)).anySatisfy(index ->
				assertThat(index.getString("name")).isEqualTo("alert_journal_day"));
		assertThat(indexes(AlertJournalEntity.COLLECTION)).anySatisfy(index ->
				assertThat(index.getString("name")).isEqualTo("alert_journal_ttl"));
	}

	@Test
	@DisplayName("M022 re-runs over a TTL index built with a different retention")
	void m022SurvivesAChangedRetention() {
		// The base class re-issues every declared index, and createIndex refuses a live one whose
		// options differ — which Mongock turns into a failed boot rather than a warning.
		this.mongo.indexOps(AlertJournalEntity.class)
				.createIndex(new org.springframework.data.mongodb.core.index.Index()
						.on("at", org.springframework.data.domain.Sort.Direction.ASC)
						.expire(java.time.Duration.ofDays(30))
						.named("alert_journal_ttl"));

		new M022AlertJournalDayIndex(this.mongo).changeSet();

		assertThat(indexes(AlertJournalEntity.COLLECTION)).anySatisfy(index -> {
			assertThat(index.getString("name")).isEqualTo("alert_journal_ttl");
			assertThat(index.get("expireAfterSeconds", Number.class).longValue())
					.as("the entity's retention wins over whatever was there")
					.isEqualTo(this.properties.reports().journalRetention().toSeconds());
		});
	}

	@Test
	@DisplayName("M008 bounds the earnings calendar from the reporting date, window from configuration")
	void m008AppliesEarningsCalendarTtl() {
		new M008EarningsCalendarIndexes(this.mongo).changeSet();

		// Expiry runs from the reporting date rather than from when the row was written, which is
		// what lets one index bound the past without touching the forward calendar. Asserting the
		// index rather than the behaviour on purpose: Mongo's reaper runs on its own schedule, so
		//
		// a test that waited for a document to vanish would be slow and flaky, and the index is
		// the thing this migration actually controls.
		assertThat(indexes(EarningsCalendarEntity.COLLECTION)).anySatisfy(index -> {
			assertThat(index.getString("name")).isEqualTo("earnings_calendar_ttl");
			assertThat(index.get("key", Document.class).keySet())
					.as("the window must run from the reporting date, not from fetchedAt — "
							+ "otherwise a row still ahead of its date would expire for age")
					.containsExactly("date");
			assertThat(index.get("expireAfterSeconds", Number.class).longValue())
					.as("the placeholder must resolve agent.earnings.calendar.retention, "
							+ "not a literal")
					.isEqualTo(this.earnings.calendar().retention().toSeconds());
		});
	}

	@Test
	@DisplayName("M009 marks funds as never reporting, so they leave the coverage gap list")
	void m009MarksNonReporters() {
		// An ETF has no earnings, so no market-data symbol would ever answer for one. Without this
		// it sits in the refused list for ever, in the one list that exists to say where coverage
		// is genuinely missing.
		new M009NonReportingInstruments(this.instrumentDocuments, this.clock).changeSet();

		assertThat(this.instruments.forIsin("LU2903252349").isReportingEarnings())
				.as("the Scalable MSCI AC World ETF must leave the earnings sweep")
				.isFalse();
		assertThat(this.instruments.forIsin("US0378331005").isReportingEarnings())
				.as("an ordinary holding is untouched — a missing flag must never silence a real "
						+ "reporter")
				.isTrue();
	}

	@Test
	@DisplayName("M013 indexes income on the two fields its readers filter by")
	void m013IndexesIncomeHistory() {
		new M013IncomeHistory(this.mongo).changeSet();

		// occurredAt carries the reconciliation window's range read; enrichedAt carries the
		// work list, which is a null-scan over the whole collection without it.
		//
		// Named for broker_transactions since the store merged: AbstractCreateIndex resolves from
		// the live entity, so a past change unit follows the entity wherever it goes.
		assertThat(indexes(CachedTransaction.COLLECTION))
				.extracting(index -> index.getString("name"))
				.contains("broker_transactions_enriched_at");
		assertThat(indexes(CachedTransaction.COLLECTION))
				.as("income is the fullest per-payment record the agent keeps and it is what a "
						+ "tax reconciliation reads years later — it must not expire")
				.noneSatisfy(index -> assertThat(index).containsKey("expireAfterSeconds"));
	}

	@Test
	@DisplayName("M014 indexes the two queries that scanned the whole trade collection")
	void m014IndexesEnrichmentQueries() {
		new M014TradeHistoryEnrichmentIndexes(this.mongo).changeSet();

		// The work list filters type + kind + status + enrichedAt and orders by occurredAt; the tax
		// join filters type + kind + enrichedAt. Both ran as collection scans over every trade.
		assertThat(indexes(CachedTransaction.COLLECTION))
				.extracting(index -> index.getString("name"))
				.contains("broker_transactions_enrichment_work", "broker_transactions_enriched");
		assertThat(indexes(CachedTransaction.COLLECTION))
				.as("trade history is the ledger's own source and must never expire")
				.noneSatisfy(index -> assertThat(index).containsKey("expireAfterSeconds"));
	}

	@Test
	@DisplayName("applying the same migration twice is a no-op, not a conflict")
	void applyingTwiceIsIdempotent() {
		new M001UsageEventsIndexes(this.mongo).changeSet();
		assertThatCode(() -> new M001UsageEventsIndexes(this.mongo).changeSet())
				.doesNotThrowAnyException();
	}

	// The durable-state TTL guard lives in NoTtlOnDurableStateTest, not here. A copy at this
	// point passed vacuously: this class drops the database and runs M001 alone, so alert_state,
	// cycle_state and extreme_state do not exist and listIndexes returns nothing to assert on.
	//
	// That test writes the state first and carries its own proof it can fail (§9).

	@Test
	@DisplayName("M051 bounds the minute prices, TTL window from configuration")
	void m051BoundsTheMinutePrices(@org.springframework.beans.factory.annotation.Value("${agent.prices.tick-retention}")
			java.time.Duration retention) {
		new M051PriceTickIndexes(this.mongo).changeSet();

		assertThat(indexes("price_ticks")).anySatisfy(index -> {
			assertThat(index.getString("name")).isEqualTo("price_ticks_ttl");
			assertThat(index.get("expireAfterSeconds", Number.class).longValue()).isEqualTo(retention.toSeconds());
		});
	}

	@Test
	@DisplayName("M052 bounds the hourly prices, TTL window from configuration")
	void m052BoundsTheHourlyPrices(@org.springframework.beans.factory.annotation.Value("${agent.prices.hour-retention}")
			java.time.Duration retention) {
		new M052PriceHourIndexes(this.mongo).changeSet();

		assertThat(indexes("price_hours")).anySatisfy(index -> {
			assertThat(index.getString("name")).isEqualTo("price_hours_ttl");
			assertThat(index.get("expireAfterSeconds", Number.class).longValue()).isEqualTo(retention.toSeconds());
		});
	}
}
