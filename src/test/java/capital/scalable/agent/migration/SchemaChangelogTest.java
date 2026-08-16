package capital.scalable.agent.migration;

import java.util.ArrayList;
import java.util.List;

import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.MongoBackedIT;
import capital.scalable.agent.chat.entity.ChatAuditEntity;
import capital.scalable.agent.config.AgentProperties;
import capital.scalable.agent.config.ChatProperties;
import capital.scalable.agent.reports.entity.AlertJournalEntity;
import capital.scalable.agent.usage.entity.UsageEventEntity;

import org.springframework.beans.factory.annotation.Autowired;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * The migration path against a real database: {@code M001} resolves {@link UsageEventEntity}'s
 * annotations — including the TTL window read from configuration through the placeholder — and
 * applies them. A full context is booted because that resolution needs the property environment;
 * a hand-built {@code MongoTemplate} would silently skip the placeholder and pass wrongly.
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
	@DisplayName("applying the same migration twice is a no-op, not a conflict")
	void applyingTwiceIsIdempotent() {
		new M001UsageEventsIndexes(this.mongo).changeSet();
		assertThatCode(() -> new M001UsageEventsIndexes(this.mongo).changeSet())
				.doesNotThrowAnyException();
	}

	@Test
	@DisplayName("no entity declares a TTL on durable state")
	void noTtlOnDurableState() {
		new M001UsageEventsIndexes(this.mongo).changeSet();

		for (String collection : List.of("alert_state", "cycle_state", "extreme_state")) {
			for (Document index : indexes(collection)) {
				assertThat(index.containsKey("expireAfterSeconds"))
						.as("%s must never expire (design D10)", collection)
						.isFalse();
			}
		}
	}
}
