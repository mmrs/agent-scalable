package capital.scalable.agent.config;

import java.io.IOException;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.mongodb.client.MongoCollection;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Updates;
import org.bson.Document;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;

import capital.scalable.agent.MongoTestSupport;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("the settings collection: seed, read, and the source Spring binds from")
class SettingsStoreTest {

	private static final Instant NOW = Instant.parse("2026-11-20T10:00:00Z");

	private static MongoTestSupport.Handle mongo;

	private MongoCollection<Document> settings;

	@BeforeAll
	static void connect() {
		mongo = MongoTestSupport.connectTo("settings_store_test");
	}

	@AfterAll
	static void close() {
		mongo.close();
	}

	@BeforeEach
	void empty() {
		mongo.dropDatabase();
		this.settings = mongo.template().getCollection(SettingsStore.COLLECTION);
	}

	@Test
	@DisplayName("a fresh database gets every seed key, and a second start inserts nothing")
	void seedingIsIdempotent() {
		Map<String, Object> seed = SettingsStore.seed();

		assertThat(SettingsStore.seedMissing(this.settings, seed, NOW)).hasSize(seed.size());
		assertThat(SettingsStore.seedMissing(this.settings, seed, NOW)).isEmpty();
		assertThat(this.settings.countDocuments()).isEqualTo(seed.size());
	}

	@Test
	@DisplayName("an edited value survives the seed, and only a missing key is put back")
	void seedingNeverOverwrites() {
		Map<String, Object> seed = SettingsStore.seed();
		SettingsStore.seedMissing(this.settings, seed, NOW);
		this.settings.updateOne(Filters.eq("_id", "agent.monitor.cron"),
				Updates.set("value", "0 */5 * * * *"));
		this.settings.deleteOne(Filters.eq("_id", "agent.earnings.tomorrow-from"));

		assertThat(SettingsStore.seedMissing(this.settings, seed, NOW))
				.containsExactly("agent.earnings.tomorrow-from");
		assertThat(SettingsStore.read(this.settings))
				.containsEntry("agent.monitor.cron", "0 */5 * * * *")
				.containsEntry("agent.earnings.tomorrow-from", "23:45");
	}

	@Test
	@DisplayName("a list is one document holding an array, and binds back as indexed keys")
	void listsAreOneDocument() {
		SettingsStore.seedMissing(this.settings, SettingsStore.seed(), NOW);

		Document up = this.settings.find(Filters.eq("_id", "agent.watch.up")).first();
		assertThat(up).isNotNull();
		assertThat(up.getList("value", Object.class)).hasSize(3);

		var source = SettingsStore.propertySource(SettingsStore.read(this.settings));
		assertThat(source.getProperty("agent.watch.up[0]")).isNotNull();
		assertThat(source.getProperty("agent.watch.up[2]")).isNotNull();
		assertThat(source.getProperty("agent.watch.up")).isNull();
	}

	@Test
	@DisplayName("a document for a protected key is skipped, whatever it says")
	void protectedDocumentsAreIgnored() {
		this.settings.insertMany(List.of(
				new Document("_id", "agent.chat.enabled").append("value", false),
				new Document("_id", "agent.console.login.codes-per-hour").append("value", 9999),
				new Document("_id", "agent.watch.enabled").append("value", true)));

		assertThat(SettingsStore.read(this.settings))
				.containsOnlyKeys("agent.watch.enabled");
	}

	@Test
	@DisplayName("the seed holds no protected key")
	void seedHoldsNoProtectedKey() {
		assertThat(SettingsStore.seed().keySet())
				.isNotEmpty()
				.noneMatch(SettingsCatalogue::isProtected);
	}

	@Test
	@DisplayName("each key's description is the comment block above it in the seed")
	void descriptionsComeFromTheSeedComments() {
		var descriptions = SettingsStore.descriptions();

		assertThat(descriptions.get("agent.earnings.watchlist"))
				.isEqualTo("Include watchlist names, not only held ones.");
		assertThat(descriptions.get("agent.prices.default-columns"))
				.startsWith("How many of them a reader sees before choosing anything")
				.contains("\n\n");
		assertThat(descriptions.values()).noneMatch(text -> text.contains("──"));
	}

	@Test
	@DisplayName("describing writes the description and never a value, and is idempotent")
	void describingNeverTouchesAValue() {
		SettingsStore.seedMissing(this.settings, SettingsStore.seed(), NOW);
		this.settings.updateOne(new Document("_id", "agent.earnings.tomorrow-from"),
				new Document("$set", new Document("value", "00:00")));

		int first = SettingsStore.describe(this.settings, SettingsStore.descriptions());
		int second = SettingsStore.describe(this.settings, SettingsStore.descriptions());

		Document boundary = this.settings.find(new Document("_id", "agent.earnings.tomorrow-from")).first();
		assertThat(boundary.getString("value")).isEqualTo("00:00");
		assertThat(boundary.getString("description")).startsWith("Berlin local");
		assertThat(first).isPositive();
		assertThat(second).isZero();
	}

	@Test
	@DisplayName("a plain-language description wins over the seed's comment, and every one names a stored key")
	void plainDescriptionsWin() {
		var descriptions = SettingsStore.descriptions();

		assertThat(descriptions.get("agent.verdict.sell-profit-pct")).startsWith("A holding becomes a SELL");
		assertThat(descriptions.get("agent.alerts.desktop-kinds")).isNotBlank();
		var seed = SettingsStore.seed().keySet();
		assertThat(descriptions.keySet()).as("a description for a key that does not exist is a typo")
				.allMatch(key -> seed.contains(key) || seed.stream().anyMatch(k -> k.startsWith(key + ".")));
	}

	@Test
	@DisplayName("every schedule has a plain description, so the seed comment naming its default times never shows")
	void everyScheduleHasAPlainDescription() throws IOException {
		Set<String> plain = new HashSet<>();
		for (PropertySource<?> source : new YamlPropertySourceLoader().load(SettingsStore.DESCRIPTIONS,
				new ClassPathResource(SettingsStore.DESCRIPTIONS))) {
			plain.addAll(List.of(((EnumerablePropertySource<?>) source).getPropertyNames()));
		}

		assertThat(SettingsStore.seed().keySet().stream()
				.map(key -> key.replaceAll("\\[\\d+]$", ""))
				.filter(key -> key.endsWith("cron") || key.endsWith(".tick") || key.endsWith(".times")))
				.isNotEmpty()
				.allMatch(plain::contains);
	}

	@Test
	@DisplayName("a protected key spelt another way, or a key the seed does not ship, is never read")
	void relaxedSpellingsAndUnknownKeysAreIgnored() {
		SettingsStore.seedMissing(this.settings, SettingsStore.seed(), NOW);
		for (String key : List.of("agent.Chat.enabled", "agent.c-hat.enabled",
				"agent.chat.providers.x.extra-args", "agent.no-such-key")) {
			this.settings.insertOne(new Document("_id", key).append("value", "x"));
		}

		var read = SettingsStore.read(this.settings);

		assertThat(read).doesNotContainKeys("agent.Chat.enabled", "agent.c-hat.enabled",
				"agent.chat.providers.x.extra-args", "agent.no-such-key");
		assertThat(SettingsCatalogue.isProtected("agent.C-HAT.Enabled")).isTrue();
		assertThat(SettingsCatalogue.isProtected("agent.watchlist")).isFalse();
		assertThat(SettingsCatalogue.isProtected("agent.scheduled-reports.providers.claude.model"))
				.as("the reports' models are the yaml's").isTrue();
		assertThat(SettingsCatalogue.isProtected("agent.scheduled-reports.model-provider"))
				.as("but which provider they use is the console's").isFalse();
	}

	@Test
	@DisplayName("a placeholder value falls back to the seed, so the key is never left unset")
	void placeholderFallsBackToTheSeed() {
		SettingsStore.seedMissing(this.settings, SettingsStore.seed(), NOW);
		this.settings.updateOne(new Document("_id", "agent.reports.pnl-filename"),
				new Document("$set", new Document("value", "'${HOME}'.html")));

		assertThat(SettingsStore.read(this.settings))
				.containsEntry("agent.reports.pnl-filename", SettingsStore.seed().get("agent.reports.pnl-filename"));
	}
}
