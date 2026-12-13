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
import capital.scalable.agent.reports.service.ReportArchiveService;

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

	@Autowired
	private ReportArchiveService reports;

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
		FileSystemUtils.deleteRecursively(this.reports.root().resolve("Settings"));
	}

	private HttpResponse<String> save(String key, String value) throws Exception {
		return form(CONSOLE_PORT, "/console/settings/propose",
				Map.of("key", key, "value", value, "_csrf", csrf("/console/settings")));
	}

	private HttpResponse<String> confirm(String code) throws Exception {
		return form(CONSOLE_PORT, "/console/settings/confirm",
				Map.of("code", code, "_csrf", csrf("/console/settings")));
	}

	private String page() throws Exception {
		return get(CONSOLE_PORT, "/console/settings", false).body();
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

		assertThat(page).contains("watch.enabled", "monitor.cron", "live", "restart",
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

		assertThat(applied.statusCode()).isEqualTo(302);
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
		String first = get(CONSOLE_PORT, "/console/activity?filter=settings", false).body();
		String second = get(CONSOLE_PORT, "/console/activity?filter=settings&page=1", false).body();

		assertThat(recent).contains("B21", "B17<", "/console/activity?filter=settings").doesNotContain("B16<");
		assertThat(first).contains("1–20 of 22 · page 1 of 2", "aria-label=\"Older\"", "B21", "B2<")
				.doesNotContain("B1<", "aria-label=\"Newer\"");
		assertThat(second).contains("21–22 of 22 · page 2 of 2", "aria-label=\"Newer\"", "B1<", "B0<")
				.doesNotContain("B21");
		assertThat(get(CONSOLE_PORT, "/console/activity?filter=settings&page=9", false).body())
				.as("past the end, the last page").contains("21–22 of 22 · page 2 of 2");
	}

	@Test
	@DisplayName("saving and cancelling return to the setting, its section open and the code asked there")
	void staysOnTheSetting() throws Exception {
		HttpResponse<String> saved = save("agent.watch.enabled", "true");

		assertThat(saved.headers().firstValue("Location")).hasValueSatisfying(
				location -> assertThat(location).endsWith("/console/settings#set-agent.watch.enabled"));
		String page = page();
		assertThat(page).contains("id=\"set-agent.watch.enabled\"", "class=\"confirm-inline\"");
		assertThat(page).containsPattern("<details class=\"panel section\" id=\"s-watch\"\\s+open");

		HttpResponse<String> cancelled = form(CONSOLE_PORT, "/console/settings/cancel",
				Map.of("_csrf", csrf("/console/settings")));
		assertThat(cancelled.headers().firstValue("Location")).hasValueSatisfying(
				location -> assertThat(location).endsWith("#set-agent.watch.enabled"));
		assertThat(this.changes.count()).isZero();

		HttpResponse<String> crafted = save("agent.no-such-key", "1");
		assertThat(crafted.headers().firstValue("Location")).hasValueSatisfying(
				location -> assertThat(location).endsWith("/console/settings"));
	}

	@Test
	@DisplayName("posting a used code again, a double tap during a slow save, shows the change made, not a failure")
	void secondPostOfAUsedCodeReadsAsDone() throws Exception {
		boolean before = this.live.watch().isEnabled();
		save("agent.watch.enabled", String.valueOf(!before));
		String code = lastCode();

		confirm(code);
		page();
		confirm(code);

		assertThat(page()).contains("agent.watch.enabled is now").doesNotContain("That code did not work");
		assertThat(this.audit.findAll()).as("written once").hasSize(1);
	}

	@Test
	@DisplayName("a channel with every kind cleared is marked Off, and stays a live change")
	void clearedChannelReadsOff() throws Exception {
		save("agent.alerts.browser-kinds", "");
		confirm(lastCode());

		assertThat(this.settings.values().get("agent.alerts.browser-kinds")).asInstanceOf(
				org.assertj.core.api.InstanceOfAssertFactories.LIST).isEmpty();
		assertThat(page()).contains("<span class=\"tag warn\">Off</span>");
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
		assertThat(page()).contains("⏳ pending")
				.as("the row says what is saved and what still runs")
				.contains("Saved as <strong>45s</strong>")
				.contains("still runs <strong>" + SettingsService.display(running) + "</strong>");
	}

	@Test
	@DisplayName("each value gets a control that fits it: switch, chips, stepper, amount and unit")
	void controlsFitTheValue() throws Exception {
		String page = page();

		assertThat(page).as("a switch").contains("✅ On", "⛔ Off");
		assertThat(page).as("alert kinds as chips").contains("type=\"checkbox\" name=\"value\" value=\"SELL\"");
		assertThat(page).as("a duration").contains("name=\"amount\"", "name=\"unit\"", "minutes");
		assertThat(page).as("a stepper").contains("bump(this, 1)");
		assertThat(page).as("a ladder as one field per entry").contains("class=\"item\"", "＋ Add",
				"onclick=\"removeItem(this)\"");
		assertThat(page).as("what a setting means, from its description")
				.contains("Include watchlist names, not only held ones.");
		assertThat(page).as("the reports' provider picked from the configured ones")
				.containsPattern("aria-label=\"agent\\.scheduled-reports\\.model-provider\"[^>]*>\\s*"
						+ "<option value=\"antigravity\" selected=\"selected\">antigravity</option>\\s*"
						+ "<option value=\"claude\">claude</option>");
		assertThat(page).as("the reports' effort as a choice, always a named one")
				.containsPattern("aria-label=\"agent\\.scheduled-reports\\.model-effort\"[^>]*>\\s*"
						+ "<option value=\"LOW\" selected=\"selected\">LOW</option>\\s*"
						+ "<option value=\"MEDIUM\">MEDIUM</option>");
		String effort = "aria-label=\"agent.scheduled-reports.model-effort\"";
		String between = page.substring(page.indexOf(effort) + effort.length(),
				page.indexOf("aria-label=\"agent.scheduled-reports.model-provider\""));
		assertThat(between).as("the reports' effort and provider listed side by side")
				.doesNotContain("aria-label=\"agent.");
		assertThat(page.indexOf("aria-label=\"agent.scheduled-reports.model-provider\""))
				.as("section-wide, so ahead of every report's own settings")
				.isLessThan(page.indexOf("aria-label=\"agent.scheduled-reports.alerts.enabled\""));
		// A report's file name sits with its switch, not in a section of its own.
		int market = page.indexOf("aria-label=\"agent.scheduled-reports.market.enabled\"");
		assertThat(page.indexOf("aria-label=\"agent.reports.market-filename\"")).isGreaterThan(market)
				.isLessThan(page.indexOf("aria-label=\"agent.scheduled-reports.pnl.enabled\""));
	}

	@Test
	@DisplayName("a duration posted as amount and unit, and kinds posted as boxes, are applied")
	void controlsPostTheirValues() throws Exception {
		form(CONSOLE_PORT, "/console/settings/propose", Map.of("key", "agent.power.poll",
				"amount", "45", "unit", "s", "_csrf", csrf("/console/settings")));
		confirm(lastCode());
		assertThat(this.settings.values()).containsEntry("agent.power.poll", "45s");

		String csrf = csrf("/console/settings");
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
		send("key=agent.verdict.realert.sell.up&value=9.0&value=&value=8.0&_csrf=" + csrf("/console/settings"));
		confirm(lastCode());
		assertThat(this.settings.values()).containsEntry("agent.verdict.realert.sell.up", List.of(9.0, 8.0));

		form(CONSOLE_PORT, "/console/settings/reset", Map.of("key", "agent.verdict.realert.sell.up",
				"_csrf", csrf("/console/settings")));
		confirm(lastCode());

		assertThat(this.settings.values()).containsEntry("agent.verdict.realert.sell.up", seeded);
	}

	@Test
	@DisplayName("an invalid value is refused with the validator's message, and no code is sent")
	void invalidValueIsRefused() throws Exception {
		save("agent.watch.up", "-1");

		String page = page();
		assertThat(page).contains("class=\"notice bad\"", "Nothing was changed");
		assertThat(page).as("the validator's words, not the binder's class names")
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
		save("agent.monitor.cron", "0 */5 * * * *");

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
