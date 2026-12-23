package capital.scalable.agent.console;

import java.io.IOException;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.mongodb.client.MongoCollection;
import org.bson.Document;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.util.FileSystemUtils;

import capital.scalable.agent.config.LiveSettings;
import capital.scalable.agent.config.SettingsStore;
import capital.scalable.agent.config.entity.SettingAuditEntity;
import capital.scalable.agent.config.repository.SettingAuditRepository;
import capital.scalable.agent.config.service.SettingsService;
import capital.scalable.agent.console.entity.SettingChangeEntity;
import capital.scalable.agent.console.repository.SettingChangeRepository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("the console's settings page changes a setting only behind a Telegram code")
class ConsoleSettingsTest extends ConsoleIT {

	private static final Pattern CODE = Pattern.compile("Code: (\\d{6})");

	/** Every confirmation text handed to Telegram, newest last. */
	private final List<String> telegram = new ArrayList<>();

	@Autowired
	private SettingsService settings;

	@Autowired
	private LiveSettings live;

	@Autowired
	private SettingAuditRepository audit;

	@Autowired
	private SettingChangeRepository changes;

	@Autowired
	private MongoTemplate mongo;

	@BeforeEach
	void signInAndRecordTelegram() throws Exception {
		this.telegram.clear();
		when(this.delivery.sendTelegram(anyString())).thenAnswer(call -> {
			this.telegram.add(call.getArgument(0));
			return true;
		});
		signIn();
	}

	/** The context is shared: put back the seed and sync, so the next test starts from it. */
	@AfterEach
	void restore() throws IOException {
		MongoCollection<Document> collection = this.mongo.getCollection(SettingsStore.COLLECTION);
		collection.deleteMany(new Document());
		SettingsStore.seedMissing(collection, SettingsStore.seed(), Instant.parse("2026-11-20T10:00:00Z"));
		SettingsStore.describe(collection, SettingsStore.descriptions());
		this.settings.syncNow();
		this.audit.deleteAll();
	}

	private HttpResponse<String> save(String key, String value) throws Exception {
		return form(CONSOLE_PORT, "/console/settings/propose",
				Map.of("key", key, "value", value, "_csrf", csrf("/console/api/me")));
	}

	private HttpResponse<String> confirm(String code) throws Exception {
		return form(CONSOLE_PORT, "/console/settings/confirm",
				Map.of("code", code, "_csrf", csrf("/console/api/me")));
	}

	private String page() throws Exception {
		return get(CONSOLE_PORT, "/console/api/settings", false).body();
	}

	private String lastCode() {
		Matcher matcher = CODE.matcher(this.telegram.getLast());
		assertThat(matcher.find()).isTrue();
		return matcher.group(1);
	}

	@Test
	@DisplayName("the page lists stored settings with live or restart, and no protected one")
	void pageListsSettings() throws Exception {
		String page = page();

		assertThat(page).contains("watch.enabled", "ingest.snapshot.cron", "\"live\":true", "\"live\":false",
				"Notification channels", "Browser notifications");
		assertThat(page).doesNotContain("chat.enabled", "security.token", "console.login");
	}

	@Test
	@DisplayName("the correct code applies a live change at once, audited as console")
	void codeAppliesLiveChange() throws Exception {
		boolean before = this.live.watch().isEnabled();

		save("agent.watch.enabled", String.valueOf(!before));

		assertThat(this.telegram).singleElement().asString()
				.contains("agent.watch.enabled → " + !before);
		assertThat(this.live.watch().isEnabled()).as("nothing changes before the code").isEqualTo(before);

		HttpResponse<String> applied = confirm(lastCode());

		assertThat(applied.statusCode()).isEqualTo(200);
		assertThat(applied.body()).contains("agent.watch.enabled is now " + !before, "\"error\":\"\"");
		assertThat(this.live.watch().isEnabled()).as("the monitor's next read").isEqualTo(!before);
		assertThat(this.audit.findAll()).singleElement().satisfies(row -> {
			assertThat(row.key()).isEqualTo("agent.watch.enabled");
			assertThat(row.source()).isEqualTo("console");
		});
		assertThat(this.changes.count()).isZero();
	}

	@Test
	@DisplayName("the settings page shows the latest changes; Activity pages the whole history, newest first")
	void historyIsPagedInActivity() throws Exception {
		for (int i = 0; i < 22; i++) {
			this.audit.save(new SettingAuditEntity("h" + i, "agent.currency", "A" + i, "B" + i,
					Instant.parse("2026-11-20T10:00:00Z").plusSeconds(i), "sync"));
		}

		String recent = page();
		String first = get(CONSOLE_PORT, "/console/api/activity?filter=settings", false).body();
		String second = get(CONSOLE_PORT, "/console/api/activity?filter=settings&page=1", false).body();

		assertThat(recent).contains("\"B21\"", "\"B17\"", "\"historyTotal\":22").doesNotContain("\"B16\"");
		assertThat(first).contains("\"page\":0,\"pages\":2", "\"shownFrom\":1,\"shownTo\":20", "B21", "\"B2\"")
				.doesNotContain("\"B1\"");
		assertThat(second).contains("\"shownFrom\":21,\"shownTo\":22", "\"B1\"", "\"B0\"")
				.doesNotContain("B21");
		assertThat(get(CONSOLE_PORT, "/console/api/activity?filter=settings&page=9", false).body())
				.as("past the end, the last page").contains("\"shownFrom\":21,\"shownTo\":22");
	}

	@Test
	@DisplayName("a saved change waits for its code, named with its value, until it is cancelled")
	void waitsForItsCode() throws Exception {
		assertThat(save("agent.watch.enabled", "true").body()).isEqualTo("{\"said\":\"\",\"error\":\"\"}");
		assertThat(page()).contains("\"held\":{\"key\":\"agent.watch.enabled\",\"value\":\"true\"");

		String cancelled = form(CONSOLE_PORT, "/console/settings/cancel",
				Map.of("_csrf", csrf("/console/api/me"))).body();
		assertThat(cancelled).contains("Nothing was changed");
		assertThat(page()).contains("\"held\":null");
		assertThat(this.changes.count()).isZero();

		assertThat(save("agent.no-such-key", "1").body()).as("a crafted key").contains("\"said\":\"\"")
				.doesNotContain("\"error\":\"\"");
	}

	@Test
	@DisplayName("posting a used code again, a double tap during a slow save, shows the change made, not a failure")
	void secondPostOfAUsedCodeReadsAsDone() throws Exception {
		boolean before = this.live.watch().isEnabled();
		save("agent.watch.enabled", String.valueOf(!before));
		String code = lastCode();

		confirm(code);

		assertThat(confirm(code).body()).contains("agent.watch.enabled is now").contains("\"error\":\"\"");
		assertThat(this.audit.findAll()).as("written once").hasSize(1);
	}

	@Test
	@DisplayName("a channel with every kind cleared is marked Off, and stays a live change")
	void clearedChannelReadsOff() throws Exception {
		save("agent.alerts.browser-kinds", "");
		confirm(lastCode());

		assertThat(this.settings.values().get("agent.alerts.browser-kinds")).asInstanceOf(
				org.assertj.core.api.InstanceOfAssertFactories.LIST).isEmpty();
		assertThat(page()).containsPattern("\"key\":\"agent.alerts.browser-kinds\"[^{]*\\{\"kind\":\"choices\",\"options\":\\[[^\\]]*\\],\"selected\":\\[\\]");
		assertThat(this.settings.pendingRestart()).doesNotContain("agent.alerts.browser-kinds");
	}

	@Test
	@DisplayName("a restart change is saved and listed as pending, not applied")
	void restartChangeIsPending() throws Exception {
		save("agent.power.poll", "45s");
		confirm(lastCode());

		assertThat(this.settings.values()).containsEntry("agent.power.poll", "45s");
		assertThat(this.settings.pendingRestart()).containsExactly("agent.power.poll");
		Object running = this.settings.startedValue("agent.power.poll").orElseThrow();
		assertThat(page()).contains("\"pending\":[\"agent.power.poll\"]")
				.as("the row says what is saved and what still runs")
				.contains("\"value\":\"45s\"", "\"pending\":true,\"running\":\"" + SettingsService.display(running) + "\"");
	}

	@Test
	@DisplayName("each value gets a control that fits it: switch, chips, stepper, amount and unit")
	void controlsFitTheValue() throws Exception {
		String page = page();

		assertThat(page).as("a switch").contains("\"kind\":\"bool\"");
		assertThat(page).as("alert kinds as chips").contains("\"kind\":\"choices\",\"options\":[\"SELL\"");
		assertThat(page).as("a duration").contains("\"kind\":\"duration\",\"options\":[\"ms\",\"s\",\"m\",\"h\",\"d\"]");
		assertThat(page).as("a stepper").contains("\"kind\":\"int\"", "\"kind\":\"decimal\"");
		assertThat(page).as("a ladder as one field per entry").containsPattern("\"kind\":\"list\"[^}]*\"items\":\\[\"[0-9.]+\",");
		assertThat(page).as("what a setting means, from its description")
				.contains("Include watchlist names, not only held ones.");
		assertThat(page).as("the reports' provider picked from the configured ones")
				.contains("\"kind\":\"choice\",\"options\":[\"antigravity\",\"claude\"],\"selected\":[\"antigravity\"]");
		String effort = "\"key\":\"agent.research.model-effort\"";
		String provider = "\"key\":\"agent.research.model-provider\"";
		String between = page.substring(page.indexOf(effort) + effort.length(), page.indexOf(provider));
		assertThat(between).as("the reports' effort as a choice, always a named one")
				.contains("\"options\":[\"LOW\",\"MEDIUM\"").contains("\"selected\":[\"LOW\"]");
		assertThat(between).as("the reports' effort and provider listed side by side")
				.doesNotContain("\"key\":\"agent.");
		assertThat(page.indexOf(provider)).as("section-wide, so ahead of every report's own settings")
				.isLessThan(page.indexOf("\"key\":\"agent.research.portfolio.enabled\""));
	}

	@Test
	@DisplayName("a duration posted as amount and unit, and kinds posted as boxes, are applied")
	void controlsPostTheirValues() throws Exception {
		form(CONSOLE_PORT, "/console/settings/propose", Map.of("key", "agent.power.poll",
				"amount", "45", "unit", "s", "_csrf", csrf("/console/api/me")));
		confirm(lastCode());
		assertThat(this.settings.values()).containsEntry("agent.power.poll", "45s");

		String csrf = csrf("/console/api/me");
		send("key=agent.alerts.telegram-kinds&value=SELL&value=WATCH&_csrf=" + csrf);
		confirm(lastCode());
		assertThat(this.settings.values()).containsEntry("agent.alerts.telegram-kinds", List.of("SELL", "WATCH"));
	}

	/** A form body with a repeated field, which a map cannot hold. */
	private void send(String body) throws Exception {
		this.browser.client().send(java.net.http.HttpRequest.newBuilder(
						java.net.URI.create("http://127.0.0.1:" + CONSOLE_PORT + "/console/settings/propose"))
				.header("Content-Type", "application/x-www-form-urlencoded")
				.POST(java.net.http.HttpRequest.BodyPublishers.ofString(body)).build(),
				HttpResponse.BodyHandlers.ofString());
	}

	@Test
	@DisplayName("a ladder posted entry by entry, a blank one dropped, is typed as the stored list; reset restores it")
	void ladderAndReset() throws Exception {
		Object seeded = this.settings.values().get("agent.verdict.realert.sell.up");
		send("key=agent.verdict.realert.sell.up&value=9.0&value=&value=8.0&_csrf=" + csrf("/console/api/me"));
		confirm(lastCode());
		assertThat(this.settings.values()).containsEntry("agent.verdict.realert.sell.up", List.of(9.0, 8.0));

		form(CONSOLE_PORT, "/console/settings/reset", Map.of("key", "agent.verdict.realert.sell.up",
				"_csrf", csrf("/console/api/me")));
		confirm(lastCode());

		assertThat(this.settings.values()).containsEntry("agent.verdict.realert.sell.up", seeded);
	}

	@Test
	@DisplayName("an invalid value is refused with the validator's message, and no code is sent")
	void invalidValueIsRefused() throws Exception {
		String refused = save("agent.watch.up", "-1").body();

		assertThat(refused).contains("Nothing was changed");
		assertThat(refused).as("the validator's words, not the binder's class names")
				.doesNotContain("capital.scalable.agent.config");
		verify(this.delivery, never()).sendTelegram(anyString());
		assertThat(this.changes.count()).isZero();
	}

	@Test
	@DisplayName("crafted posts for a protected, an unknown or a yaml-held key are refused before any code")
	void craftedKeysAreRefused() throws Exception {
		save("agent.chat.enabled", "true");
		save("agent.chat.providers.claude.extra-args", "--dangerously-skip-permissions");
		save("agent.no-such-key", "1");
		// The test profile sets this one, and a profile file wins over the database.
		save("agent.ingest.snapshot.cron", "0 */5 * * * *");

		verify(this.delivery, never()).sendTelegram(anyString());
		assertThat(this.changes.count()).isZero();
		assertThat(this.mongo.getCollection(SettingsStore.COLLECTION)
				.countDocuments(new Document("_id", "agent.chat.enabled"))).isZero();
	}

	@Test
	@DisplayName("wrong codes past the limit discard the change, and the right code then writes nothing")
	void wrongCodesWriteNothing() throws Exception {
		boolean before = this.live.watch().isEnabled();
		save("agent.watch.enabled", String.valueOf(!before));
		String code = lastCode();
		String wrong = code.equals("000000") ? "111111" : "000000";

		for (int i = 0; i < 5; i++) {
			confirm(wrong);
		}
		confirm(code);

		assertThat(this.live.watch().isEnabled()).isEqualTo(before);
		assertThat(this.audit.count()).isZero();
	}

	@Test
	@DisplayName("a code entered after its expiry writes nothing")
	void lateCodeWritesNothing() throws Exception {
		boolean before = this.live.watch().isEnabled();
		save("agent.watch.enabled", String.valueOf(!before));
		SettingChangeEntity held = this.changes.findById(USER).orElseThrow();
		this.changes.save(new SettingChangeEntity(held.username(), held.key(), held.value(),
				held.salt(), held.hash(), Instant.parse("2000-01-01T00:00:00Z"), 0));

		confirm(lastCode());

		assertThat(this.live.watch().isEnabled()).isEqualTo(before);
		assertThat(this.audit.count()).isZero();
	}
}
