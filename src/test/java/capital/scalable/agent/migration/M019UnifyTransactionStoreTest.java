package capital.scalable.agent.migration;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;

import org.bson.Document;
import org.bson.types.Decimal128;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.MongoBackedIT;
import capital.scalable.agent.broker.entity.CachedTradeEntity;
import capital.scalable.agent.broker.entity.CachedTransaction;
import capital.scalable.agent.broker.entity.TransactionType;
import capital.scalable.agent.income.entity.CachedIncomeEntity;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The store merge against a real database.
 *
 * <p>Documents are inserted as the previous build wrote them — {@code executedAt}, no {@code type},
 * no {@code _class} — because that is what the migration will actually meet.
 */
@DisplayName("M019 unifies the transaction store")
class M019UnifyTransactionStoreTest extends MongoBackedIT {

	@Autowired
	private MongoTemplate mongo;

	@BeforeEach
	void wipe() {
		this.mongo.getDb().drop();
	}

	@Test
	@DisplayName("copies both sources, stamping the type and renaming the trade's timestamp")
	void copiesBothSources() {
		insertOldTrade("tx-buy", "2026-01-05T10:00:00");
		insertOldIncome("tx-div", "2026-02-01T00:00:00");

		new M019UnifyTransactionStore(this.mongo).unify();

		Document trade = merged("tx-buy");
		assertThat(trade.getString("type")).isEqualTo("SECURITY");
		assertThat(trade.get("occurredAt")).isNotNull();
		assertThat(trade).as("the old name must not survive beside the new one")
				.doesNotContainKey("executedAt");

		assertThat(merged("tx-div").getString("type")).isEqualTo("CASH");
		assertThat(count(CachedTransaction.COLLECTION)).isEqualTo(2);
	}

	@Test
	@DisplayName("leaves both source collections untouched, which is what makes rollback a jar swap")
	void leavesSourcesIntact() {
		insertOldTrade("tx-buy", "2026-01-05T10:00:00");
		insertOldIncome("tx-div", "2026-02-01T00:00:00");

		new M019UnifyTransactionStore(this.mongo).unify();

		assertThat(count("trade_history")).isEqualTo(1);
		assertThat(count("income_history")).isEqualTo(1);
	}

	@Test
	@DisplayName("a second run writes nothing new rather than duplicating")
	void isIdempotent() {
		insertOldTrade("tx-buy", "2026-01-05T10:00:00");

		new M019UnifyTransactionStore(this.mongo).unify();
		new M019UnifyTransactionStore(this.mongo).unify();

		assertThat(count(CachedTransaction.COLLECTION)).isEqualTo(1);
	}

	@Test
	@DisplayName("refuses a transaction id present in both sources rather than overwriting one")
	void refusesCollidingIds() {
		insertOldTrade("tx-same", "2026-01-05T10:00:00");
		insertOldIncome("tx-same", "2026-02-01T00:00:00");

		assertThatThrownBy(() -> new M019UnifyTransactionStore(this.mongo).unify())
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("tx-same");
	}

	@Test
	@DisplayName("a document written by the previous build reads back as an entity, with no _class")
	void oldDocumentsReadBackThroughTheEntity() {
		insertOldTrade("tx-buy", "2026-01-05T10:00:00");
		insertOldIncome("tx-div", "2026-02-01T00:00:00");

		new M019UnifyTransactionStore(this.mongo).unify();

		// docs/conventions.md §2: a store refactor must not change what is on disk, and the proof
		// inserts a document exactly as the old code wrote it — no _class hint — then reads it.
		assertThat(merged("tx-buy")).doesNotContainKey("_class");

		CachedTradeEntity trade = this.mongo.findById("tx-buy", CachedTradeEntity.class);
		assertThat(trade).isNotNull();
		assertThat(trade.type()).isEqualTo(TransactionType.SECURITY);
		assertThat(trade.isin()).isEqualTo("US1");
		assertThat(trade.occurredAt()).isEqualTo(LocalDateTime.parse("2026-01-05T10:00:00"));

		CachedIncomeEntity income = this.mongo.findById("tx-div", CachedIncomeEntity.class);
		assertThat(income).isNotNull();
		assertThat(income.type()).isEqualTo(TransactionType.CASH);
		assertThat(income.currency()).isEqualTo("EUR");
	}

	@Test
	@DisplayName("a type-filtered read never sees the other kind's rows")
	void typeFilteringSeparatesTheKinds() {
		insertOldTrade("tx-buy", "2026-01-05T10:00:00");
		insertOldIncome("tx-div", "2026-02-01T00:00:00");

		new M019UnifyTransactionStore(this.mongo).unify();

		assertThat(ids(TransactionType.SECURITY)).containsExactly("tx-buy");
		assertThat(ids(TransactionType.CASH)).containsExactly("tx-div");
	}

	private List<String> ids(TransactionType type) {
		return this.mongo.getCollection(CachedTransaction.COLLECTION)
				.find(new Document("type", type.name()))
				.map(document -> document.getString("_id"))
				.into(new java.util.ArrayList<>());
	}

	private Document merged(String id) {
		return this.mongo.getCollection(CachedTransaction.COLLECTION)
				.find(new Document("_id", id)).first();
	}

	private long count(String collection) {
		return this.mongo.getCollection(collection).countDocuments();
	}

	/** Exactly the shape the build before the merge wrote: executedAt, no type, no _class. */
	private void insertOldTrade(String id, String at) {
		this.mongo.getCollection("trade_history").insertOne(new Document("_id", id)
				.append("executedAt", java.util.Date.from(
						LocalDateTime.parse(at).toInstant(java.time.ZoneOffset.UTC)))
				.append("isin", "US1")
				.append("name", "Some Corp")
				.append("kind", "BUY")
				.append("status", "settled")
				.append("cancelled", false)
				.append("quantity", new Decimal128(new java.math.BigDecimal("10")))
				.append("amount", new Decimal128(new java.math.BigDecimal("1000")))
				.append("lastSyncedAt", java.util.Date.from(Instant.parse("2026-01-05T11:00:00Z"))));
	}

	/** Income already used occurredAt, so only the type stamp is added to it. */
	private void insertOldIncome(String id, String at) {
		this.mongo.getCollection("income_history").insertOne(new Document("_id", id)
				.append("occurredAt", java.util.Date.from(
						LocalDateTime.parse(at).toInstant(java.time.ZoneOffset.UTC)))
				.append("kind", "DISTRIBUTION")
				.append("status", "settled")
				.append("relatedIsin", "US1")
				.append("name", "Some Corp dividend")
				.append("currency", "EUR")
				.append("amount", new Decimal128(new java.math.BigDecimal("12.07")))
				.append("lastSyncedAt", java.util.Date.from(Instant.parse("2026-02-01T11:00:00Z"))));
	}
}
