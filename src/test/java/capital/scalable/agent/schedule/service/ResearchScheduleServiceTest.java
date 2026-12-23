package capital.scalable.agent.schedule.service;

import org.mockito.ArgumentMatchers;
import java.math.BigDecimal;
import java.util.stream.Stream;
import java.util.ArrayList;
import java.util.function.Consumer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

import capital.scalable.agent.jobs.repository.JobRunRepository;
import capital.scalable.agent.research.model.ResearchKind;
import capital.scalable.agent.jobs.entity.JobRunEntity;
import capital.scalable.agent.config.JobsProperties;
import capital.scalable.agent.jobs.service.JobMonitorService;
import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.chat.exception.BackendException;
import capital.scalable.agent.chat.service.AnswerBackendService;
import capital.scalable.agent.chat.service.ChatAuditService;
import capital.scalable.agent.chat.service.ChatProviderRegistryService;
import capital.scalable.agent.config.AgentProperties;
import capital.scalable.agent.config.ResearchProperties;
import capital.scalable.agent.mcp.PortfolioTools;
import capital.scalable.agent.mcp.ReportTools;
import capital.scalable.agent.reports.service.AlertJournalReportService;
import capital.scalable.agent.reports.service.CashFlowReportService;
import capital.scalable.agent.reports.service.EarningsReactionReportService;

import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.scheduling.support.CronExpression;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * The report schedule: what fires when, what never repeats, and what a failed model run leaves.
 *
 * <p>Times are Berlin wall time. The fixed clock stamps outcomes and files; {@code runDue} takes
 * the tick's own time, so a test walks the schedule minute by minute without a timer.
 */
class ResearchScheduleServiceTest {

	private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");

	/** Each provider's report model, unlike its chat model, so a test can tell which one ran. */
	private static final Map<String, ResearchProperties.ReportProvider> MODELS = Map.of(
			"claude", new ResearchProperties.ReportProvider("claude-sonnet-5"),
			"antigravity", new ResearchProperties.ReportProvider("gemini-pro"));

	/** A Monday. */
	private static final LocalDate DAY = LocalDate.of(2026, 9, 28);

	@TempDir
	Path root;


	private ReportTools reports;

	private capital.scalable.agent.research.service.ResearchStoreService store;

	private ChatProviderRegistryService providers;

	private AnswerBackendService backend;

	private ChatAuditService audit;

	@BeforeEach
	void setUp() {
		AgentProperties properties = new AgentProperties(null, null, null, null, null, null,
				new AgentProperties.ReportProperties(this.root.toString(), 2, 25, Duration.ofDays(365)),
				null);
		this.reports = mock(ReportTools.class);
		this.store = mock(capital.scalable.agent.research.service.ResearchStoreService.class);
		this.backend = mock(AnswerBackendService.class);
		this.providers = mock(ChatProviderRegistryService.class);
		when(this.providers.defaultName()).thenReturn("claude");
		when(this.providers.find("claude")).thenReturn(Optional.of(new ChatProviderRegistryService
				.Provider("claude", "claude", "claude-sonnet-5", this.backend, () -> { })));
		when(this.providers.unavailableReason("claude")).thenReturn(Optional.empty());
		this.audit = mock(ChatAuditService.class);
	}

	private static ZonedDateTime at(int hour, int minute, int second) {
		return ZonedDateTime.of(DAY.atTime(hour, minute, second), BERLIN);
	}

	private static ResearchProperties schedule(boolean portfolio, boolean research,
			boolean market) {
		return new ResearchProperties("0 * * * * *",
				new ResearchProperties.PortfolioSchedule(portfolio,
						List.of("0 0 8 * * MON-FRI")),
				new ResearchProperties.Schedule(market, List.of("0 30 22 * * MON-FRI")),
				null, null, MODELS);
	}

	/** Constructed at {@code boot}: the schedule's window opens there. */
	private ResearchScheduleService service(ResearchProperties properties,
			ZonedDateTime boot) {
		return new ResearchScheduleService(this.reports, this.store,
				properties,
				this.providers, this.audit, () -> SessionMode.READ_ONLY,
				Clock.fixed(boot.toInstant(), ZoneId.of("UTC")), BERLIN);
	}

	/** Writes the kind's report for {@link #DAY} and stamps it as written at {@code when}. */
	private void written(ResearchKind kind, ZonedDateTime when) throws Exception {
		capital.scalable.agent.research.model.ResearchKind wanted =
				capital.scalable.agent.research.model.ResearchKind.valueOf(kind.name());
		capital.scalable.agent.research.entity.ResearchEntity entity =
				new capital.scalable.agent.research.entity.ResearchEntity("id", wanted, DAY.toString(),
						when.toInstant(), "OK", null, null, null, null, "READ-ONLY", "MONITOR", null, "{}");
		when(this.store.storedSince(org.mockito.ArgumentMatchers.eq(wanted), any())).thenAnswer(call ->
				when.toInstant().isBefore(call.<java.time.Instant>getArgument(1)) ? Optional.empty()
						: Optional.of(entity));
	}

	/** Makes a builder call write its file, as the real tool does. */
	private void writesWhenBuilt(ResearchKind kind, ZonedDateTime when) {
		doAnswer(invocation -> {
			written(kind, when);
			return null;
		}).when(this.reports).buildPortfolioReport(any());
	}

	@Test
	@DisplayName("a kind fires once at its time — not before, not again the minute after")
	void firesOnceAtItsTime() {
		ResearchScheduleService service = service(schedule(true, false, false),
				at(7, 58, 30));
		portfolioRunStores(at(7, 59, 0));

		assertThat(service.runDue(at(7, 59, 0))).isEmpty();
		assertThat(service.runDue(at(8, 0, 0))).containsExactly(ResearchKind.PORTFOLIO);
		assertThat(service.runDue(at(8, 1, 0))).isEmpty();
		verify(this.backend, times(1)).answer(anyString(), isNull(), any());
	}

	@Test
	@DisplayName("a report time changed after start applies at the next tick, no restart")
	void changedTimeIsLive() {
		ResearchProperties eight = schedule(true, false, false);
		ResearchProperties nine = new ResearchProperties(eight.tick(),
				new ResearchProperties.PortfolioSchedule(true, List.of("0 0 9 * * MON-FRI")),
				eight.market(), eight.modelProvider(), eight.modelEffort(), eight.providers());
		AtomicReference<ResearchProperties> synced = new AtomicReference<>(eight);
		ResearchScheduleService service = new ResearchScheduleService(this.reports,
				this.store, synced::get, this.providers, this.audit,
				() -> SessionMode.READ_ONLY, Clock.fixed(at(7, 58, 30).toInstant(), ZoneId.of("UTC")),
				BERLIN);

		synced.set(nine);

		assertThat(service.runDue(at(8, 0, 0))).isEmpty();
		assertThat(service.runDue(at(9, 0, 0))).containsExactly(ResearchKind.PORTFOLIO);
	}

	@Test
	@DisplayName("a firing before the service existed is not caught up at boot")
	void noCatchUpAtBoot() {
		// The host was off at 08:00 and came back at 08:00:30.
		ResearchScheduleService service = service(schedule(true, false, false),
				at(8, 0, 30));

		assertThat(service.runDue(at(8, 1, 0))).isEmpty();
		verifyNoInteractions(this.reports);
	}

	@Test
	@DisplayName("a disabled kind never runs, and spends nothing")
	void disabledKindNeverRuns() {
		ResearchScheduleService service = service(schedule(false, false, false),
				at(22, 29, 0));

		assertThat(service.runDue(at(23, 20, 0))).isEmpty();
		verifyNoInteractions(this.reports, this.backend, this.audit);
	}


	@Test
	@DisplayName("a report already written after its firing time is not generated again")
	void alreadyWrittenIsSkipped() throws Exception {
		ResearchScheduleService service = service(schedule(true, false, false), at(7, 59, 0));
		written(ResearchKind.PORTFOLIO, at(8, 0, 20));

		service.runDue(at(8, 1, 0));

		verify(this.reports, never()).buildPortfolioReport(any());
		assertThat(lastOutcome(service, "portfolio")).isEqualTo("already written");
	}

	@Test
	@DisplayName("a morning report does not suppress the evening firing")
	void morningReportDoesNotSuppress() throws Exception {
		ResearchScheduleService service = service(schedule(true, false, false), at(7, 59, 0));
		portfolioRunStores(at(8, 0, 1));

		service.runDue(at(8, 0, 0));

		verify(this.backend).answer(anyString(), isNull(), any());
	}

	@Test
	@DisplayName("times are Berlin wall time on both sides of the October clock change")
	void followsBerlinDaylightSaving() {
		CronExpression pnl = CronExpression.parse("0 15 23 * * MON-FRI");

		// Friday 23.10.2026 is summer time; Monday 26.10.2026, after the change, is winter time.
		ZonedDateTime summer = ResearchScheduleService.latestFiring(pnl,
				ZonedDateTime.of(LocalDateTime.of(2026, 10, 23, 23, 0), BERLIN),
				ZonedDateTime.of(LocalDateTime.of(2026, 10, 23, 23, 30), BERLIN)).orElseThrow();
		ZonedDateTime winter = ResearchScheduleService.latestFiring(pnl,
				ZonedDateTime.of(LocalDateTime.of(2026, 10, 24, 0, 0), BERLIN),
				ZonedDateTime.of(LocalDateTime.of(2026, 10, 26, 23, 30), BERLIN)).orElseThrow();

		assertThat(summer.toLocalTime()).hasToString("23:15");
		assertThat(summer.getOffset().getTotalSeconds()).isEqualTo(2 * 3600);
		assertThat(winter.toLocalDate()).isEqualTo(LocalDate.of(2026, 10, 26));
		assertThat(winter.toLocalTime()).hasToString("23:15");
		assertThat(winter.getOffset().getTotalSeconds()).isEqualTo(3600);
	}

	@Test
	@DisplayName("a kind with two crons fires at each, and the later one wins a window holding both")
	void twoCrons() {
		List<CronExpression> crons = List.of(CronExpression.parse("0 45 7 * * MON-FRI"),
				CronExpression.parse("0 5 23 * * MON-FRI"));

		assertThat(ResearchScheduleService.latestFiring(crons, at(7, 0, 0), at(8, 0, 0)))
				.contains(at(7, 45, 0));
		assertThat(ResearchScheduleService.latestFiring(crons, at(8, 0, 0), at(23, 10, 0)))
				.contains(at(23, 5, 0));
		assertThat(ResearchScheduleService.latestFiring(crons, at(7, 0, 0), at(23, 10, 0)))
				.contains(at(23, 5, 0));
		assertThat(ResearchScheduleService.latestFiring(crons, at(8, 0, 0), at(23, 0, 0))).isEmpty();
	}

	// --- model-backed runs ---

	private void marketRunWrites(ZonedDateTime when) {
		when(this.backend.answer(anyString(), isNull(), any())).thenAnswer(invocation -> {
			written(ResearchKind.MARKET, when);
			return new AnswerBackendService.Answer("wrote it", AnswerBackendService.Usage.NONE,
					"session-1", false);
		});
	}

	private ResearchScheduleService marketAt2229() {
		return service(schedule(false, false, true), at(22, 29, 0));
	}

	/** The model run stores its portfolio result at {@code when}. */
	private void portfolioRunStores(ZonedDateTime when) {
		when(this.backend.answer(anyString(), isNull(), any())).thenAnswer(invocation -> {
			written(ResearchKind.PORTFOLIO, when);
			return new AnswerBackendService.Answer("stored", AnswerBackendService.Usage.NONE, null, false);
		});
	}

	private String lastOutcome(ResearchScheduleService service, String kind) {
		return service.lines(at(22, 31, 0)).stream().filter(line -> kind.equals(line.kind()))
				.findFirst().orElseThrow().last().text();
	}

	@Test
	@DisplayName("a market run that writes its file is generated, audited, and never resumes chat")
	void marketRunWritesItsFile() {
		ResearchScheduleService service = marketAt2229();
		marketRunWrites(at(22, 29, 0));

		service.runDue(at(22, 30, 0));

		assertThat(lastOutcome(service, "market")).isEqualTo("stored");
		ArgumentCaptor<ChatAuditService.Entry> entry =
				ArgumentCaptor.forClass(ChatAuditService.Entry.class);
		verify(this.audit).record(entry.capture(), any());
		assertThat(entry.getValue().exchangeId()).isEqualTo("scheduled-market-2026-09-28");
		assertThat(entry.getValue().chatId()).isNull();
		assertThat(entry.getValue().question()).contains("report_market")
				.contains("Do not send the report anywhere")
				.contains("The only server tools for this are playbook_get and report_market");
		verify(this.backend).answer(anyString(), isNull(), any());
	}

	@Test
	@DisplayName("a market run that writes nothing fails, and no substitute is written")
	void marketRunWithoutAFileFails() {
		ResearchScheduleService service = marketAt2229();
		when(this.backend.answer(anyString(), isNull(), any())).thenReturn(new AnswerBackendService.Answer(
				"done!", AnswerBackendService.Usage.NONE, null, false, List.of("WebSearch")));

		service.runDue(at(22, 30, 0));

		assertThat(lastOutcome(service, "market"))
				.startsWith("failed: the run ended without storing its result")
				.contains("refused WebSearch");
		verify(this.store).fail(any(), anyString(), anyString(), anyString(), any(), eq("MONITOR"));
	}

	@Test
	@DisplayName("a backend failure is recorded as the market brief's outcome")
	void backendFailureIsRecorded() {
		ResearchScheduleService service = marketAt2229();
		when(this.backend.answer(anyString(), isNull(), any()))
				.thenThrow(new BackendException("timed out after 10m"));

		service.runDue(at(22, 30, 0));

		assertThat(lastOutcome(service, "market")).isEqualTo("failed: timed out after 10m");
		verify(this.audit).record(any(), any());
	}

	@Test
	@DisplayName("an unavailable provider fails the market brief without running anything")
	void unavailableProviderFailsMarket() {
		ResearchScheduleService service = marketAt2229();
		when(this.providers.unavailableReason("claude")).thenReturn(Optional.of("not signed in"));

		service.runDue(at(22, 30, 0));

		assertThat(lastOutcome(service, "market"))
				.isEqualTo("failed: the claude provider is unavailable: not signed in");
		verifyNoInteractions(this.backend, this.audit);
		verify(this.store).fail(eq(ResearchKind.MARKET), eq("the claude provider is unavailable: not signed in"),
				eq("claude"), isNull(), any(), any());
	}

	/** The market brief at 22:30 with the reports' provider named. */
	private ResearchScheduleService marketOn(String provider) {
		return marketOn(provider, null);
	}

	private ResearchScheduleService marketOn(String provider, ResearchProperties.Effort effort) {
		ResearchProperties market = schedule(false, false, true);
		return service(new ResearchProperties(market.tick(), market.portfolio(), market.market(), provider, effort, MODELS), at(22, 29, 0));
	}

	@Test
	@DisplayName("the reports' effort reaches the run")
	void effortReachesTheRun() {
		when(this.backend.answer(anyString(), isNull(), any())).thenAnswer(invocation -> {
			written(ResearchKind.MARKET, at(22, 29, 0));
			return new AnswerBackendService.Answer("wrote it", AnswerBackendService.Usage.NONE,
					null, false);
		});
		ResearchScheduleService service = marketOn(null, ResearchProperties.Effort.HIGH);

		service.runDue(at(22, 30, 0));

		assertThat(lastOutcome(service, "market")).isEqualTo("stored");
		verify(this.backend).answer(anyString(), isNull(),
				eq(new AnswerBackendService.Overrides("claude-sonnet-5", "high")));
	}

	@Test
	@DisplayName("a named reports provider writes the brief, not chat's default")
	void namedProviderRunsTheBrief() {
		AnswerBackendService other = mock(AnswerBackendService.class);
		when(this.providers.unavailableReason("antigravity")).thenReturn(Optional.empty());
		when(this.providers.find("antigravity")).thenReturn(Optional.of(new ChatProviderRegistryService
				.Provider("antigravity", "antigravity", "gemini", other, () -> { })));
		when(other.answer(anyString(), isNull(), any())).thenAnswer(invocation -> {
			written(ResearchKind.MARKET, at(22, 29, 0));
			return new AnswerBackendService.Answer("wrote it", AnswerBackendService.Usage.NONE,
					null, false);
		});
		ResearchScheduleService service = marketOn(" antigravity ");

		service.runDue(at(22, 30, 0));

		assertThat(lastOutcome(service, "market")).isEqualTo("stored");
		verify(other).answer(anyString(), isNull(), any());
		verifyNoInteractions(this.backend);
		ArgumentCaptor<ChatAuditService.Attribution> by =
				ArgumentCaptor.forClass(ChatAuditService.Attribution.class);
		verify(this.audit).record(any(), by.capture());
		assertThat(by.getValue().backend()).isEqualTo("antigravity");
		assertThat(by.getValue().model()).as("the report model, not chat's").isEqualTo("gemini-pro");
		verify(other).answer(anyString(), isNull(),
				eq(new AnswerBackendService.Overrides("gemini-pro", null)));
	}

	@Test
	@DisplayName("a reports provider that is not configured fails the run and names it")
	void unknownProviderFailsMarket() {
		when(this.providers.unavailableReason("gemni"))
				.thenReturn(Optional.of("no provider named \"gemni\" is configured"));
		ResearchScheduleService service = marketOn("gemni");

		service.runDue(at(22, 30, 0));

		assertThat(lastOutcome(service, "market")).isEqualTo(
				"failed: the gemni provider is unavailable: no provider named \"gemni\" is configured");
		verifyNoInteractions(this.backend, this.audit);
	}

	@Test
	@DisplayName("a provider with no report model fails the run, naming the key")
	void unmodelledProviderFailsMarket() {
		ResearchProperties market = schedule(false, false, true);
		ResearchScheduleService service = service(new ResearchProperties(market.tick(), market.portfolio(), market.market(),
				null, null, Map.of("antigravity", new ResearchProperties.ReportProvider(
						"gemini-pro"))), at(22, 29, 0));

		service.runDue(at(22, 30, 0));

		assertThat(lastOutcome(service, "market")).isEqualTo("failed: no report model for the "
				+ "claude provider under agent.research.providers");
		verifyNoInteractions(this.backend, this.audit);
	}

	@Test
	@DisplayName("startup refuses a configured provider that has no report model")
	void startupNamesTheUnmodelledProvider() {
		when(this.providers.names()).thenReturn(List.of("antigravity", "claude", "codex"));

		assertThatThrownBy(() -> service(schedule(false, false, true), at(22, 29, 0)))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("names no model for codex;");
	}

	@Test
	@DisplayName("failed portfolio research is recorded as failed, with its reason")
	void portfolioResearchFallsBack() {
		ResearchScheduleService service = service(schedule(true, true, false),
				at(7, 59, 0));
		when(this.providers.unavailableReason("claude")).thenReturn(Optional.of("not signed in"));

		service.runDue(at(8, 0, 0));

		assertThat(lastOutcome(service, "portfolio"))
				.isEqualTo("failed: the claude provider is unavailable: not signed in");
	}

	@Test
	@DisplayName("successful portfolio research writes no second, research-free brief")
	void portfolioResearchSucceeds() {
		ResearchScheduleService service = service(schedule(true, true, false),
				at(7, 59, 0));
		when(this.backend.answer(anyString(), isNull(), any())).thenAnswer(invocation -> {
			written(ResearchKind.PORTFOLIO, at(7, 59, 0));
			return new AnswerBackendService.Answer("ok", AnswerBackendService.Usage.NONE, null,
					false);
		});

		service.runDue(at(8, 0, 0));

		verify(this.reports, never()).buildPortfolioReport(any());
		assertThat(lastOutcome(service, "portfolio")).isEqualTo("stored with research");
	}

	@Test
	@DisplayName("one kind failing does not cost the kinds after it in the same tick")
	void oneFailureDoesNotStopTheRest() throws Exception {
		ResearchProperties properties = new ResearchProperties("0 * * * * *",
				new ResearchProperties.PortfolioSchedule(true, List.of("0 30 22 * * MON-FRI")),
				new ResearchProperties.Schedule(true, List.of("0 30 22 * * MON-FRI")),
				null, null, MODELS);
		ResearchScheduleService service = service(properties, at(22, 29, 0));
		when(this.backend.answer(anyString(), isNull(), any())).thenAnswer(invocation -> {
			if (invocation.<String>getArgument(0).contains("portfolio brief")) {
				throw new IllegalStateException("broker down");
			}
			written(ResearchKind.MARKET, at(22, 29, 0));
			return new AnswerBackendService.Answer("wrote it", AnswerBackendService.Usage.NONE, "s", false);
		});

		service.runDue(at(22, 30, 0));

		assertThat(lastOutcome(service, "portfolio")).isEqualTo("failed: broker down");
		assertThat(lastOutcome(service, "market")).isEqualTo("stored");
	}

	@Test
	@DisplayName("status names every kind: its next firing, or that it is off")
	void statusLines() {
		ResearchScheduleService service = service(schedule(true, true, false), at(9, 0, 0));

		List<ResearchScheduleService.Line> lines = service.lines(at(9, 0, 0));

		assertThat(lines).extracting(ResearchScheduleService.Line::kind)
				.containsExactly("portfolio", "market");
		assertThat(lines.get(0).next()).isEqualTo(at(8, 0, 0).plusDays(1));
		assertThat(lines.get(1).enabled()).isFalse();
		assertThat(lines.get(1).next()).isNull();
		assertThat(lines).allSatisfy(line -> assertThat(line.last()).isNull());
	}

	@Test
	@DisplayName("status can be read while a model run holds the tick")
	void statusIsNotBlockedByAModelRun() {
		ResearchScheduleService service = marketAt2229();
		when(this.backend.answer(anyString(), isNull(), any())).thenAnswer(invocation -> {
			// Another thread, as the background_status tool would be: it must not wait for us.
			var read = java.util.concurrent.CompletableFuture
					.supplyAsync(() -> service.lines(at(22, 30, 30)));
			assertThat(read.get(2, java.util.concurrent.TimeUnit.SECONDS)).hasSize(2);
			written(ResearchKind.MARKET, at(22, 29, 0));
			return new AnswerBackendService.Answer("ok", AnswerBackendService.Usage.NONE, null,
					false);
		});

		service.runDue(at(22, 30, 0));

		assertThat(lastOutcome(service, "market")).isEqualTo("stored");
	}

	@Test
	@DisplayName("a researched run whose brief carries no research says so")
	void researchedRunWithoutResearchSaysSo() {
		ResearchScheduleService service = service(schedule(true, true, false),
				at(7, 59, 0));
		when(this.backend.answer(anyString(), isNull(), any())).thenAnswer(invocation -> {
			written(ResearchKind.PORTFOLIO, at(7, 59, 0));
			when(this.store.latest(capital.scalable.agent.research.model.ResearchKind.PORTFOLIO))
					.thenReturn(Optional.of(new capital.scalable.agent.research.entity.ResearchEntity("id",
							capital.scalable.agent.research.model.ResearchKind.PORTFOLIO, DAY.toString(),
							at(7, 59, 0).toInstant(), "OK", null, null, null, null, "READ-ONLY", "MONITOR",
							null, "{}")));
			when(this.store.read(any(), org.mockito.ArgumentMatchers.eq(ReportTools.PortfolioFindings.class)))
					.thenReturn(new ReportTools.PortfolioFindings(List.of()));
			return new AnswerBackendService.Answer("ok", AnswerBackendService.Usage.NONE, null,
					false);
		});

		service.runDue(at(8, 0, 0));

		assertThat(lastOutcome(service, "portfolio"))
				.isEqualTo("stored without research: the model supplied none");
	}

	@Test
	@DisplayName("a model-backed prompt opens with the Berlin and New York time of the run")
	void promptCarriesTheTime() {
		ResearchScheduleService service = service(schedule(false, false, false),
				at(16, 30, 0));

		String prompt = service.withTime(ResearchScheduleService.MARKET_PROMPT);

		// 16:30 in Berlin on 28.09.2026 is 10:30 in New York: an hour into the US session.
		assertThat(prompt).startsWith("It is Monday 28 September 2026, 16:30 in Berlin, which is "
				+ "Monday 28 September 2026, 10:30 in New York.\n")
				.endsWith(ResearchScheduleService.MARKET_PROMPT);
	}

	@Test
	@DisplayName("a brief's prompt lists the names itself, without a figure, so the long portfolio_status is not called")
	void promptListsTheNames() {
		ResearchScheduleService service = service(schedule(false, false, false), at(16, 30, 0));
		PortfolioTools.HoldingVerdict held = new PortfolioTools.HoldingVerdict("US0378331005", "Apple", null, "AAPL",
				"HOLD", false, false, BigDecimal.ONE, new BigDecimal("320.125"), null, null, null, null, null, null,
				null, null, null, null, null);
		PortfolioTools.WatchedInstrument watched = new PortfolioTools.WatchedInstrument("US7960508882", "Samsung",
				null, null, new BigDecimal("3095"), "EUR", null, false);
		service.namesFrom(() -> new PortfolioTools.PortfolioStatus("READ-ONLY", "MONITOR", "EUR", List.of(held),
				List.of(), List.of(watched), List.of(), true, "Monitoring is current.", "2026-12-23T00:00:00Z"));

		assertThat(service.names(false)).contains("must not be called", "Monitoring is current.",
				"US0378331005 | Apple | AAPL").doesNotContain("Samsung", "320.125");
		assertThat(service.names(true)).contains("US7960508882 | Samsung | none, search by name")
				.doesNotContain("3095");
	}

	@Test
	@DisplayName("names that cannot be read fail the run by name, and no model is started without them")
	void unreadableNamesFailTheRun() {
		ResearchScheduleService service = service(schedule(false, false, true), at(22, 29, 30));
		service.namesFrom(() -> {
			throw new IllegalStateException("no connection");
		});

		service.runDue(at(22, 30, 10));

		verify(this.store).fail(any(), ArgumentMatchers.contains("the stored names could not be read"),
				any(), any(), any(), any());
		verify(this.backend, never()).answer(any(), any(), any());
	}

	@Test
	@DisplayName("each report is a job of its own on the Jobs page, described by push and kept with its outcome")
	void eachReportIsItsOwnJob() {
		ResearchScheduleService service = service(schedule(true, false, false), at(7, 59, 0));
		portfolioRunStores(at(7, 59, 30));
		JobRunRepository store = mock(JobRunRepository.class);
		List<JobRunEntity> kept = new ArrayList<>();
		when(store.save(any())).thenAnswer(call -> {
			kept.add(call.getArgument(0));
			return call.getArgument(0);
		});
		@SuppressWarnings("unchecked")
		ObjectProvider<ScheduledTaskHolder> holders = mock(ObjectProvider.class);
		when(holders.orderedStream()).thenAnswer(call -> Stream.empty());
		JobMonitorService monitor = new JobMonitorService(holders,
				Clock.fixed(at(8, 1, 0).toInstant(), ZoneId.of("UTC")), store,
				() -> new JobsProperties(Duration.ofDays(7)));
		try {
			@SuppressWarnings("unchecked")
			ObjectProvider<JobMonitorService> provider = mock(ObjectProvider.class);
			doAnswer(call -> {
				call.<Consumer<JobMonitorService>>getArgument(0).accept(monitor);
				return null;
			}).when(provider).ifAvailable(any());
			when(provider.getIfAvailable()).thenReturn(monitor);
			service.recordRunsWith(provider);

			assertThat(service.runDue(at(8, 1, 0))).containsExactly(ResearchKind.PORTFOLIO);

			assertThat(kept).singleElement().satisfies(run -> {
				assertThat(run.job()).isEqualTo("report.portfolio");
				assertThat(run.outcome()).isEqualTo("ok");
				assertThat(run.note()).isEqualTo("stored with research");
			});
			assertThat(monitor.jobs()).hasSize(2)
					.anySatisfy(job -> {
						assertThat(job.name()).isEqualTo("💼 Portfolio brief");
						assertThat(job.state()).isEqualTo("ok");
						assertThat(job.schedule()).isEqualTo("cron 0 0 8 * * MON-FRI");
					})
					.anySatisfy(job -> {
						assertThat(job.key()).isEqualTo("report.market");
						assertThat(job.state()).isEqualTo("off");
					});
		}
		finally {
			monitor.destroy();
		}
	}
}
