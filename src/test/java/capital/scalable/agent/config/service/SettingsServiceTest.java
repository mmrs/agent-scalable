package capital.scalable.agent.config.service;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import com.mongodb.client.MongoCollection;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Updates;
import org.bson.Document;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.BaseIT;
import capital.scalable.agent.config.AgentProperties;
import capital.scalable.agent.config.EarningsProperties;
import capital.scalable.agent.config.EarningsReactionProperties;
import capital.scalable.agent.config.ReminderProperties;
import capital.scalable.agent.market.service.EarningsCalendarSweepService;
import capital.scalable.agent.market.service.FollowedSymbolsService;
import capital.scalable.agent.mcp.EarningsTools;
import capital.scalable.agent.mcp.ReminderTools;
import capital.scalable.agent.reminders.service.ReminderEvaluationService;
import capital.scalable.agent.reports.service.EarningsReactionService;
import capital.scalable.agent.schedule.service.EarningsCalendarScheduleService;
import capital.scalable.agent.schedule.service.EarningsDigestService;
import capital.scalable.agent.cash.service.ProjectionCalculatorService;
import capital.scalable.agent.portfolio.service.PriceWindowService;
import capital.scalable.agent.chat.service.AlertDeliveryService;
import capital.scalable.agent.config.AlertKind;
import capital.scalable.agent.config.PriceProperties;
import capital.scalable.agent.config.LiveSettings;
import capital.scalable.agent.config.SettingsStore;
import capital.scalable.agent.config.repository.SettingAuditRepository;
import capital.scalable.agent.mcp.BotTools;
import capital.scalable.agent.mcp.ThresholdTools;
import capital.scalable.agent.reports.service.ReportArchiveService;
import capital.scalable.agent.schedule.service.BackgroundStatusService.Component;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.util.FileSystemUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("the sync engine copies the database into the running configuration")
class SettingsServiceTest extends BaseIT {

	@Autowired
	private SettingsService settings;

	@Autowired
	private LiveSettings live;

	@Autowired
	private MongoTemplate mongo;

	@Autowired
	private SettingAuditRepository audit;

	@Autowired
	private Environment environment;

	@Autowired
	private BotTools status;

	@Autowired
	private ThresholdTools thresholds;

	@Autowired
	private ReportArchiveService reports;

	@Autowired
	private AlertDeliveryService delivery;

	@Autowired
	private org.springframework.context.ApplicationContext context;

	@Autowired
	private PriceWindowService windows;

	@Autowired
	private ProjectionCalculatorService projection;

	private Path exports() {
		return this.reports.root().resolve("Settings");
	}

	private MongoCollection<Document> collection() {
		return this.mongo.getCollection(SettingsStore.COLLECTION);
	}

	private void store(String key, Object value) {
		collection().updateOne(Filters.eq("_id", key), Updates.set("value", value));
	}

	/** The context is shared: put back the seed and sync, so the next test starts from it. */
	@AfterEach
	void restore() throws IOException {
		collection().deleteMany(new Document());
		SettingsStore.seedMissing(collection(), SettingsStore.seed(),
				Instant.parse("2026-11-20T10:00:00Z"));
		SettingsStore.describe(collection(), SettingsStore.descriptions());
		this.settings.syncNow();
		this.audit.deleteAll();
		FileSystemUtils.deleteRecursively(exports());
	}

	private Component settingsLine() {
		return this.status.getBackgroundStatus().stream()
				.filter(component -> component.name().equals("settings"))
				.findFirst().orElseThrow();
	}

	@Test
	@DisplayName("the monitor reads its live settings from the sync engine, not a startup copy")
	void theLiveSeamIsTheSyncEngine() {
		assertThat(this.live).isSameAs(this.settings);
	}

	@Test
	@DisplayName("a direct database edit to the watch switch is live after one sync, no restart")
	void watchSwitchIsLive() throws IOException {
		boolean before = this.live.watch().isEnabled();
		store("agent.watch.enabled", !before);

		this.settings.syncNow();

		assertThat(this.live.watch().isEnabled()).isEqualTo(!before);
		assertThat(this.settings.pendingRestart()).isEmpty();
		assertThat(this.audit.findAll()).singleElement().satisfies(row -> {
			assertThat(row.key()).isEqualTo("agent.watch.enabled");
			assertThat(row.source()).isEqualTo("sync");
		});
		try (var files = Files.list(exports())) {
			assertThat(files.toList()).singleElement().satisfies(file -> assertThat(
					Files.readString(file)).contains("agent.watch.enabled: " + !before));
		}

		store("agent.watch.enabled", before);
		this.settings.syncNow();
		try (var files = Files.list(exports())) {
			assertThat(files.toList()).as("one file, rewritten with the latest values").singleElement()
					.satisfies(file -> {
						assertThat(file.getFileName().toString()).isEqualTo("Settings.txt");
						assertThat(Files.readString(file)).contains("agent.watch.enabled: " + before);
					});
		}
	}

	@Test
	@DisplayName("a re-alert ladder edit reaches threshold_list on the next sync")
	void ladderIsLive() {
		store("agent.verdict.realert.sell.up", List.of(9.0, 8.0, 7.0));

		this.settings.syncNow();

		assertThat(this.thresholds.getThresholds().sell().up())
				.containsExactly(new BigDecimal("9.0"), new BigDecimal("8.0"),
						new BigDecimal("7.0"));
	}

	@Test
	@DisplayName("every settings record is served as last synced")
	void recordsAreServedAsSynced() {
		store("agent.prices.implausible-move-pct", 40);

		this.settings.syncNow();

		assertThat(this.live.get(PriceProperties.class).implausibleMovePct()).isEqualByComparingTo("40");
	}

	@Test
	@DisplayName("alert routing follows a desktop-kinds change on the next alert, no restart")
	void alertRoutingIsLive() {
		store("agent.alerts.desktop-kinds", List.of("SELL"));

		this.settings.syncNow();

		assertThat(this.delivery.routing().desktop()).containsExactly(AlertKind.SELL);
		assertThat(this.settings.pendingRestart()).isEmpty();
	}

	@Test
	@DisplayName("the brief's price columns follow a change on the next read, no restart")
	void priceColumnsAreLive() {
		store("agent.prices.default-columns", 1);
		store("agent.prices.change-windows", List.of(7, 30));

		this.settings.syncNow();

		assertThat(this.windows.defaultWindowKeys()).hasSize(1);
		assertThat(this.windows.windows()).hasSize(3);
		assertThat(this.settings.pendingRestart()).isEmpty();
	}

	@Test
	@DisplayName("the projection's horizons follow a change on the next projection, no restart")
	void projectionIsLive() {
		store("agent.projection.horizons-months", List.of(7));

		this.settings.syncNow();

		assertThat(this.projection.project(LocalDate.parse("2026-11-20"), "EUR", List.of(), 0, null,
				null, null, null).horizons()).containsExactly(7);
	}

	@Test
	@DisplayName("a restart key is stored and synced, but listed as waiting for the next start")
	void restartKeyIsPending() {
		store("agent.monitor.interval", "7m");

		this.settings.syncNow();

		assertThat(this.settings.pendingRestart()).containsExactly("agent.monitor.interval");
		assertThat(settingsLine().configured()).isTrue();
		assertThat(settingsLine().detail()).contains("agent.monitor.interval");
	}

	@Test
	@DisplayName("an invalid value is refused, the previous values stay, and the status says so")
	void invalidValueIsRefused() {
		var before = this.live.watch().up();
		store("agent.watch.up", List.of(-1.0));

		this.settings.syncNow();

		assertThat(this.live.watch().up()).isEqualTo(before);
		assertThat(this.settings.refusal()).isPresent();
		assertThat(settingsLine().configured()).isFalse();
		assertThat(settingsLine().detail()).contains("refused");
		assertThat(this.audit.findAll()).isEmpty();
		assertThat(exports()).doesNotExist();
	}

	@Test
	@DisplayName("a document for a protected key changes nothing")
	void protectedKeyIsIgnored() {
		String yaml = this.environment.getProperty("agent.chat.enabled");
		collection().insertOne(new Document("_id", "agent.chat.enabled").append("value", "nope"));

		this.settings.syncNow();

		assertThat(this.environment.getProperty("agent.chat.enabled")).isEqualTo(yaml);
		assertThat(this.settings.values()).doesNotContainKey("agent.chat.enabled");
		assertThat(this.settings.refusal()).isEmpty();
	}

	@Test
	@DisplayName("a key held above the database names its source in words a person reads")
	void heldSourcesAreReadable() {
		assertThat(SettingsService.readable("commandLineArgs")).isEqualTo("a startup argument");
		assertThat(SettingsService.readable("systemEnvironment")).isEqualTo("an environment variable");
		assertThat(SettingsService.readable("Config resource 'class path resource "
				+ "[application-test.yaml]' via location 'optional:classpath:/'"))
				.isEqualTo("application-test.yaml");
		assertThat(this.settings.heldAbove("agent.monitor.interval")).hasValue("application-test.yaml");
	}

	@Test
	@DisplayName("every earnings and reminder reader holds the live settings, not a startup copy")
	void earningsAndReminderReadersAreLive() {
		store("agent.earnings.watchlist", false);
		store("agent.earnings.reaction.active-until", 20);
		store("agent.reminders.grace", "3h");

		this.settings.syncNow();

		for (Object reader : List.of(this.context.getBean(EarningsTools.class),
				this.context.getBean(EarningsDigestService.class),
				this.context.getBean(EarningsCalendarSweepService.class),
				this.context.getBean(FollowedSymbolsService.class),
				this.context.getBean(EarningsCalendarScheduleService.class))) {
			Object held = org.springframework.test.util.ReflectionTestUtils.getField(reader,
					reader instanceof EarningsCalendarScheduleService ? "settings" : "earnings");
			assertThat(((EarningsProperties) ((java.util.function.Supplier<?>) held).get()).watchlist())
					.as(reader.getClass().getSimpleName()).isFalse();
		}
		Object reaction = org.springframework.test.util.ReflectionTestUtils.getField(
				this.context.getBean(EarningsReactionService.class), "settings");
		assertThat(((EarningsReactionProperties) ((java.util.function.Supplier<?>) reaction).get())
				.activeUntil()).isEqualTo(20);
		for (Object reader : List.of(this.context.getBean(ReminderEvaluationService.class),
				this.context.getBean(ReminderTools.class))) {
			Object held = org.springframework.test.util.ReflectionTestUtils.getField(reader, "settings");
			assertThat(((ReminderProperties) ((java.util.function.Supplier<?>) held).get()).grace())
					.as(reader.getClass().getSimpleName()).hasHours(3);
		}
		assertThat(this.settings.pendingRestart()).isEmpty();
	}

	@Test
	@DisplayName("the sell and buy lines reach threshold_list and the brief's verdicts on the next read")
	void verdictLinesAreLive() {
		store("agent.verdict.sell-profit-pct", 9.5);
		store("agent.verdict.min-abs-gain", 40.0);

		this.settings.syncNow();

		assertThat(this.thresholds.getThresholds().sellProfitPct()).isEqualByComparingTo("9.5");
		assertThat(this.live.verdict().minAbsGain()).isEqualByComparingTo("40");
		Object held = org.springframework.test.util.ReflectionTestUtils.getField(
				this.context.getBean(capital.scalable.agent.portfolio.service.PortfolioService.class),
				"properties");
		assertThat(((AgentProperties) ((java.util.function.Supplier<?>) held).get()).verdict()
				.sellProfitPct()).isEqualByComparingTo("9.5");
		assertThat(this.settings.pendingRestart()).isEmpty();
	}

	@Test
	@DisplayName("market hours, report settings and the brief's research switch apply without a restart")
	void hoursAndReportsAreLive() {
		var hours = this.context.getBean(capital.scalable.agent.schedule.service.MarketHoursService.class);
		Instant evening = Instant.parse("2026-11-19T20:30:00Z");   // a Thursday, 21:30 in Berlin
		assertThat(hours.decide(evening).shouldRun()).isTrue();
		store("agent.market-hours.close", "21:00");
		store("agent.reports.max-news-per-instrument", 4);
		store("agent.scheduled-reports.portfolio.research", false);
		store("agent.scheduled-reports.pnl.enabled", false);

		this.settings.syncNow();

		assertThat(hours.decide(evening).shouldRun()).isFalse();
		assertThat(this.reports.maxNewsPerInstrument()).isEqualTo(4);
		Object held = org.springframework.test.util.ReflectionTestUtils.getField(this.context.getBean(
				capital.scalable.agent.schedule.service.ReportScheduleService.class), "properties");
		assertThat(((capital.scalable.agent.config.ScheduledReportsProperties)
				((java.util.function.Supplier<?>) held).get()).portfolio().isResearched()).isFalse();
		assertThat(((capital.scalable.agent.config.ScheduledReportsProperties)
				((java.util.function.Supplier<?>) held).get()).pnl().isEnabled()).isFalse();
		assertThat(this.settings.pendingRestart()).isEmpty();
	}

	@Test
	@DisplayName("a report filename that would leave the archive is refused, by the sync and by the console")
	void filenamesStayInTheArchive() {
		for (String pattern : List.of("'../x.html'", "'/etc/x'", "yyyyMMdd'/x.html'", "{{",
				"yyyy'.'MM'.'dd'.html'")) {
			assertThatThrownBy(() -> this.settings.check("agent.reports.pnl-filename", pattern))
					.as(pattern).isInstanceOf(SettingsService.RefusedChangeException.class);
		}
		store("agent.reports.pnl-filename", "'../../x.html'");

		this.settings.syncNow();

		assertThat(this.settings.refusal()).isPresent();
	}

	@Test
	@DisplayName("a ${...} placeholder is refused, so no value can print a secret")
	void placeholdersAreRefused() {
		assertThatThrownBy(() -> this.settings.check("agent.reports.pnl-filename", "'${AGENT_TOKEN}'"))
				.isInstanceOf(SettingsService.RefusedChangeException.class);
		store("agent.reports.pnl-filename", "'${AGENT_TOKEN}'.html");

		this.settings.syncNow();

		assertThat(this.settings.values().get("agent.reports.pnl-filename")).asString()
				.doesNotContain("${");
	}


	@Test
	@DisplayName("after a refused edit, putting back the running value is accepted, and repairs the sync")
	void aRefusedValueCanBePutBack() {
		Object running = this.settings.values().get("agent.watch.up");
		var bound = this.live.watch().up();
		store("agent.watch.up", List.of(-1.0));
		this.settings.syncNow();
		assertThat(this.settings.refusal()).isPresent();

		this.audit.deleteAll();
		this.settings.apply("agent.watch.up", running, "console");

		assertThat(this.settings.refusal()).isEmpty();
		assertThat(this.live.watch().up()).isEqualTo(bound);
		assertThat(this.audit.findAll()).as("the repair is in the history, as the console's")
				.singleElement().satisfies(row -> {
					assertThat(row.key()).isEqualTo("agent.watch.up");
					assertThat(row.source()).isEqualTo("console");
				});
	}

	@Test
	@DisplayName("a placeholder document can be repaired by writing the default back over it")
	void placeholderCanBeRepaired() {
		Object fallback = SettingsStore.seed().get("agent.reports.pnl-filename");
		store("agent.reports.pnl-filename", "'${HOME}'.html");
		this.settings.syncNow();

		this.settings.apply("agent.reports.pnl-filename", fallback, "console");

		assertThat(collection().find(new org.bson.Document("_id", "agent.reports.pnl-filename"))
				.first().get("value")).isEqualTo(fallback);
	}


	@Test
	@DisplayName("two refused values are repaired one after the other; the first is saved and said held back")
	void refusedValuesAreRepairedInTurn() {
		Object up = this.settings.values().get("agent.watch.up");
		Object down = this.settings.values().get("agent.watch.down");
		store("agent.watch.up", List.of(-1.0));
		store("agent.watch.down", List.of(-1.0));
		this.settings.syncNow();

		assertThat(this.settings.apply("agent.watch.up", up, "console"))
				.as("a repair back to the value in force is in force").isEmpty();
		assertThat(this.settings.refusal()).as("the other refused value still holds the sync back")
				.isPresent();
		assertThat(collection().find(new org.bson.Document("_id", "agent.watch.up")).first()
				.get("value")).isEqualTo(up);

		assertThat(this.settings.apply("agent.watch.down", down, "console")).isEmpty();
		assertThat(this.settings.refusal()).isEmpty();
	}

	@Test
	@DisplayName("two report kinds may not share a folder, so neither lists nor overwrites the other")
	void reportFoldersStayApart() {
		Object portfolio = this.settings.values().get("agent.reports.portfolio-filename");

		assertThatThrownBy(() -> this.settings.check("agent.reports.pnl-filename", portfolio))
				.isInstanceOf(SettingsService.RefusedChangeException.class);
	}

	@Test
	@DisplayName("a value that would break a stored set that binds today is refused before any code")
	void aClashWithTheStoredSetIsRefused() {
		store("agent.reports.pnl-filename", "yyyyMMdd' - Elsewhere.html'");

		assertThatThrownBy(() -> this.settings.check("agent.reports.volume-filename",
				"yyyyMMdd' - Elsewhere.txt'"))
				.isInstanceOf(SettingsService.RefusedChangeException.class);
	}

	@Test
	@DisplayName("a console change held back by a refused value is recorded as the console's when it applies")
	void aHeldChangeIsCreditedToTheConsole() {
		Object up = this.settings.values().get("agent.watch.up");
		boolean before = this.live.watch().isEnabled();
		store("agent.watch.up", List.of(-1.0));
		this.settings.syncNow();
		assertThat(this.settings.apply("agent.watch.enabled", !before, "console")).isPresent();

		store("agent.watch.up", up);
		this.settings.syncNow();

		assertThat(this.audit.findAll()).anySatisfy(row -> {
			assertThat(row.key()).isEqualTo("agent.watch.enabled");
			assertThat(row.source()).isEqualTo("console");
		});
	}

	@Test
	@DisplayName("beside a refused value, a repair goes through but a value adding its own problem is refused")
	void aNewProblemIsRefusedEvenBesideARefusedValue() {
		Object down = this.settings.values().get("agent.watch.down");
		store("agent.watch.up", List.of(-1.0));
		store("agent.watch.down", List.of(-2.0));
		store("agent.reports.pnl-filename", "yyyyMMdd' - Elsewhere.html'");

		assertThatThrownBy(() -> this.settings.check("agent.reports.volume-filename",
				"yyyyMMdd' - Elsewhere.txt'"))
				.isInstanceOf(SettingsService.RefusedChangeException.class);
		assertThatCode(() -> this.settings.check("agent.watch.down", down)).doesNotThrowAnyException();
	}

	@Test
	@DisplayName("a change to a key deleted meanwhile is refused, never reported as saved")
	void aDeletedKeyIsNotSaved() {
		boolean before = this.live.watch().isEnabled();
		collection().deleteOne(new org.bson.Document("_id", "agent.watch.enabled"));

		assertThatThrownBy(() -> this.settings.apply("agent.watch.enabled", !before, "console"))
				.isInstanceOf(SettingsService.RefusedChangeException.class)
				.hasMessageContaining("no longer stored");
	}

	@Test
	@DisplayName("a held console write is forgotten once the set binds, so a later hand edit is not credited to it")
	void heldWritesAreForgotten() {
		Object up = this.settings.values().get("agent.watch.up");
		boolean before = this.live.watch().isEnabled();
		store("agent.watch.up", List.of(-1.0));
		this.settings.syncNow();
		assertThat(this.settings.apply("agent.watch.enabled", !before, "console")).isPresent();

		store("agent.watch.enabled", before);
		store("agent.watch.up", up);
		this.settings.syncNow();
		this.audit.deleteAll();
		store("agent.watch.enabled", !before);
		this.settings.syncNow();

		assertThat(this.audit.findAll()).singleElement()
				.satisfies(row -> assertThat(row.source()).isEqualTo("sync"));
	}

	@Test
	@DisplayName("a repair back to the running value is in the history even while another value is refused")
	void aRepairIsRecordedWhileStillRefused() {
		Object up = this.settings.values().get("agent.watch.up");
		store("agent.watch.up", List.of(-1.0));
		store("agent.watch.down", List.of(-1.0));
		this.settings.syncNow();
		this.audit.deleteAll();

		assertThat(this.settings.apply("agent.watch.up", up, "console"))
				.as("back to the value in force, so in force, though another key keeps the sync refused")
				.isEmpty();

		assertThat(this.audit.findAll()).singleElement().satisfies(row -> {
			assertThat(row.key()).isEqualTo("agent.watch.up");
			assertThat(row.source()).isEqualTo("console");
		});
	}

	@Test
	@DisplayName("a power warning set later than the host's shutdown is refused, since it would never go out")
	void powerWarningMustPrecedeShutdown() {
		assertThatThrownBy(() -> this.settings.apply("agent.power.alert-after", "20m", "console"))
				.isInstanceOf(SettingsService.RefusedChangeException.class)
				.hasMessageContaining("shorter than agent.power.shutdown-after");
	}

	@Test
	@DisplayName("a decimal setting stored as a whole number still takes a fraction")
	void decimalTakesAFraction() {
		store("agent.prices.implausible-move-pct", 35);
		this.settings.syncNow();

		assertThat(this.settings.prepare("agent.prices.implausible-move-pct", "37.5")).isEqualTo(37.5);
		assertThat(this.settings.prepare("agent.prices.implausible-move-pct", "40")).isEqualTo(40);
	}
}
