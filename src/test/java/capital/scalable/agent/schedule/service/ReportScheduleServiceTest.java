package capital.scalable.agent.schedule.service;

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
import capital.scalable.agent.jobs.entity.JobRunEntity;
import capital.scalable.agent.config.JobsProperties;
import capital.scalable.agent.jobs.service.JobMonitorService;
import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.chat.exception.BackendException;
import capital.scalable.agent.chat.service.AnswerBackendService;
import capital.scalable.agent.chat.service.ChatAuditService;
import capital.scalable.agent.chat.service.ChatProviderRegistryService;
import capital.scalable.agent.config.AgentProperties;
import capital.scalable.agent.config.ScheduledReportsProperties;
import capital.scalable.agent.mcp.ReportTools;
import capital.scalable.agent.reports.service.AlertJournalReportService;
import capital.scalable.agent.reports.service.CashFlowReportService;
import capital.scalable.agent.reports.service.EarningsReactionReportService;
import capital.scalable.agent.reports.service.ReportArchiveService;
import capital.scalable.agent.reports.service.ReportArchiveService.Kind;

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
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * The report schedule: what fires when, what never repeats, and what a failed model run leaves.
 *
 * <p>Times are Berlin wall time. The fixed clock stamps outcomes and files; {@code runDue} takes
 * the tick's own time, so a test walks the schedule minute by minute without a timer.
 */
class ReportScheduleServiceTest {

	private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");

	/** Each provider's report model, unlike its chat model, so a test can tell which one ran. */
	private static final Map<String, ScheduledReportsProperties.ReportProvider> MODELS = Map.of(
			"claude", new ScheduledReportsProperties.ReportProvider("claude-sonnet-5"),
			"antigravity", new ScheduledReportsProperties.ReportProvider("gemini-pro"));

	/** A Monday. */
	private static final LocalDate DAY = LocalDate.of(2026, 9, 28);

	@TempDir
	Path root;

	private ReportArchiveService archive;

	private ReportTools reports;

	private CashFlowReportService cashFlow;

	private EarningsReactionReportService reactions;

	private ChatProviderRegistryService providers;

	private AnswerBackendService backend;

	private ChatAuditService audit;

	private AlertJournalReportService alerts;

	@BeforeEach
	void setUp() {
		AgentProperties properties = new AgentProperties(null, null, null, null, null,
				new AgentProperties.ReportProperties(this.root.toString(),
						"yyyyMMdd' - Portfolio Brief.html'", "yyyyMMdd' - Realized P&L.html'",
						"yyyyMMdd' - Trading Volume.html'",
						"yyyyMMdd' - Projection.html'",
						"yyyyMMdd' - Cash Flow.html'",
						"yyyyMMdd' - Daily Stock Report.html'",
				"yyyyMMdd' - Alert Journal.html'", "'Earnings Reaction.html'", 2, 25, Duration.ofDays(365)),
				null);
		this.archive = new ReportArchiveService(properties, "", BERLIN);
		this.reports = mock(ReportTools.class);
		this.cashFlow = mock(CashFlowReportService.class);
		this.reactions = mock(EarningsReactionReportService.class);
		this.backend = mock(AnswerBackendService.class);
		this.providers = mock(ChatProviderRegistryService.class);
		when(this.providers.defaultName()).thenReturn("claude");
		when(this.providers.find("claude")).thenReturn(Optional.of(new ChatProviderRegistryService
				.Provider("claude", "claude", "claude-sonnet-5", this.backend, () -> { })));
		when(this.providers.unavailableReason("claude")).thenReturn(Optional.empty());
		this.audit = mock(ChatAuditService.class);
		this.alerts = mock(AlertJournalReportService.class);
	}

	private static ZonedDateTime at(int hour, int minute, int second) {
		return ZonedDateTime.of(DAY.atTime(hour, minute, second), BERLIN);
	}

	private static ScheduledReportsProperties schedule(boolean pnl, boolean portfolio,
			boolean research, boolean market) {
		return new ScheduledReportsProperties("0 * * * * *",
				new ScheduledReportsProperties.Schedule(pnl, List.of("0 15 23 * * MON-FRI")),
				// Off here for the same reason the alert journal is below.
				new ScheduledReportsProperties.Schedule(false, List.of("0 15 23 * * MON-FRI")),
				new ScheduledReportsProperties.Schedule(false, null),
				new ScheduledReportsProperties.Schedule(false, null),
				new ScheduledReportsProperties.PortfolioSchedule(portfolio,
						List.of("0 0 8 * * MON-FRI"), research),
				new ScheduledReportsProperties.Schedule(market, List.of("0 30 22 * * MON-FRI")),
				// Off in the shared fixture: every existing case asserts the three that were here
				// first, and a fourth kind firing inside their windows would change their counts.
				new ScheduledReportsProperties.Schedule(false, List.of("0 0/30 6-23 * * MON-FRI")),
				new ScheduledReportsProperties.Schedule(false, null), null, null, MODELS);
	}

	/** The P&L and the volume report on their shipped 23:15, everything else off. */
	private static ScheduledReportsProperties evening(boolean pnl, boolean volume) {
		return evening(pnl, volume, false);
	}

	/** The three 23:15 kinds that came before cash flow, on their shipped cron. */
	private static ScheduledReportsProperties evening(boolean pnl, boolean volume,
			boolean projection) {
		return evening(pnl, volume, projection, false);
	}

	/** The four 23:15 kinds on their shipped cron, everything else off. */
	private static ScheduledReportsProperties evening(boolean pnl, boolean volume,
			boolean projection, boolean cashFlow) {
		return new ScheduledReportsProperties("0 * * * * *",
				new ScheduledReportsProperties.Schedule(pnl, List.of("0 15 23 * * MON-FRI")),
				new ScheduledReportsProperties.Schedule(volume, List.of("0 15 23 * * MON-FRI")),
				new ScheduledReportsProperties.Schedule(projection, List.of("0 15 23 * * MON-FRI")),
				new ScheduledReportsProperties.Schedule(cashFlow, List.of("0 15 23 * * MON-FRI")),
				new ScheduledReportsProperties.PortfolioSchedule(false, null, false),
				new ScheduledReportsProperties.Schedule(false, null),
				new ScheduledReportsProperties.Schedule(false, null),
				new ScheduledReportsProperties.Schedule(false, null), null, null, MODELS);
	}

	/** Constructed at {@code boot}: the schedule's window opens there. */
	private ReportScheduleService service(ScheduledReportsProperties properties,
			ZonedDateTime boot) {
		return new ReportScheduleService(this.reports, this.cashFlow, this.reactions, this.archive,
				this.alerts,
				properties,
				this.providers, this.audit, () -> SessionMode.READ_ONLY,
				Clock.fixed(boot.toInstant(), ZoneId.of("UTC")), BERLIN);
	}

	/** Writes the kind's report for {@link #DAY} and stamps it as written at {@code when}. */
	private void written(Kind kind, ZonedDateTime when) throws Exception {
		Path file = this.archive.write(kind, DAY, "x");
		Files.setLastModifiedTime(file, FileTime.from(when.toInstant()));
	}

	/** Makes a builder call write its file, as the real tool does. */
	private void writesWhenBuilt(Kind kind, ZonedDateTime when) {
		doAnswer(invocation -> {
			written(kind, when);
			return null;
		}).when(this.reports).buildPnlReport();
	}

	@Test
	@DisplayName("a kind fires once at its time — not before, not again the minute after")
	void firesOnceAtItsTime() {
		ReportScheduleService service = service(schedule(false, true, false, false),
				at(7, 58, 30));

		assertThat(service.runDue(at(7, 59, 0))).isEmpty();
		assertThat(service.runDue(at(8, 0, 0))).containsExactly(Kind.PORTFOLIO);
		assertThat(service.runDue(at(8, 1, 0))).isEmpty();
		verify(this.reports).buildPortfolioReport(null);
	}

	@Test
	@DisplayName("a report time changed after start applies at the next tick, no restart")
	void changedTimeIsLive() {
		ScheduledReportsProperties eight = schedule(false, true, false, false);
		ScheduledReportsProperties nine = new ScheduledReportsProperties(eight.tick(), eight.pnl(),
				eight.volume(), eight.projection(), eight.cashFlow(),
				new ScheduledReportsProperties.PortfolioSchedule(true, List.of("0 0 9 * * MON-FRI"), false),
				eight.market(), eight.alerts(), eight.earningsReaction(), eight.modelProvider(), eight.modelEffort(),
				eight.providers());
		AtomicReference<ScheduledReportsProperties> synced = new AtomicReference<>(eight);
		ReportScheduleService service = new ReportScheduleService(this.reports, this.cashFlow,
				this.reactions, this.archive, this.alerts, synced::get, this.providers, this.audit,
				() -> SessionMode.READ_ONLY, Clock.fixed(at(7, 58, 30).toInstant(), ZoneId.of("UTC")),
				BERLIN);

		synced.set(nine);

		assertThat(service.runDue(at(8, 0, 0))).isEmpty();
		assertThat(service.runDue(at(9, 0, 0))).containsExactly(Kind.PORTFOLIO);
	}

	@Test
	@DisplayName("a firing before the service existed is not caught up at boot")
	void noCatchUpAtBoot() {
		// The host was off at 08:00 and came back at 08:00:30.
		ReportScheduleService service = service(schedule(false, true, false, false),
				at(8, 0, 30));

		assertThat(service.runDue(at(8, 1, 0))).isEmpty();
		verifyNoInteractions(this.reports);
	}

	@Test
	@DisplayName("a firing that lands during a long run is found by the next tick")
	void firingDuringALongRunIsFound() {
		ReportScheduleService service = service(schedule(true, false, false, false),
				at(23, 14, 0));

		// The 23:14 tick ran long; the next one only starts at 23:17.
		assertThat(service.runDue(at(23, 14, 0))).isEmpty();
		assertThat(service.runDue(at(23, 17, 0))).containsExactly(Kind.PNL);
	}

	@Test
	@DisplayName("a disabled kind never runs, and spends nothing")
	void disabledKindNeverRuns() {
		ReportScheduleService service = service(schedule(false, false, false, false),
				at(22, 29, 0));

		assertThat(service.runDue(at(23, 20, 0))).isEmpty();
		verifyNoInteractions(this.reports, this.backend, this.audit);
	}

	@Test
	@DisplayName("token-free kinds run before model-backed ones in the same tick")
	void tokenFreeFirst() {
		// PORTFOLIO precedes PNL among the kinds, so only the sort can put the P&L first.
		ScheduledReportsProperties properties = new ScheduledReportsProperties("0 * * * * *",
				new ScheduledReportsProperties.Schedule(true, List.of("0 30 22 * * MON-FRI")),
				new ScheduledReportsProperties.Schedule(false, null),
				new ScheduledReportsProperties.Schedule(false, null),
				new ScheduledReportsProperties.Schedule(false, null),
				new ScheduledReportsProperties.PortfolioSchedule(true,
						List.of("0 30 22 * * MON-FRI"), true),
				new ScheduledReportsProperties.Schedule(false, null),
				new ScheduledReportsProperties.Schedule(false, null),
				new ScheduledReportsProperties.Schedule(false, null), null, null, MODELS);
		ReportScheduleService service = service(properties, at(22, 29, 0));
		when(this.backend.answer(anyString(), isNull(), any())).thenAnswer(invocation -> {
			written(Kind.PORTFOLIO, at(22, 29, 0));
			return new AnswerBackendService.Answer("ok", AnswerBackendService.Usage.NONE, null,
					false);
		});

		assertThat(service.runDue(at(22, 30, 0))).containsExactly(Kind.PNL, Kind.PORTFOLIO);
		InOrder order = inOrder(this.reports, this.backend);
		order.verify(this.reports).buildPnlReport();
		order.verify(this.backend).answer(anyString(), isNull(), any());
	}

	@Test
	@DisplayName("the volume report fires at 23:15 Berlin, queued behind the P&L in that minute")
	void volumeFollowsThePnl() {
		ReportScheduleService service = service(evening(true, true), at(23, 14, 30));

		assertThat(service.runDue(at(23, 15, 0))).containsExactly(Kind.PNL, Kind.VOLUME);
		InOrder order = inOrder(this.reports);
		order.verify(this.reports).buildPnlReport();
		order.verify(this.reports).buildVolumeReport();
	}

	/** What the tool returns; {@code unavailable} null is a projection that stated everything. */
	private static ReportTools.BuiltProjection projected(String unavailable) {
		return new ReportTools.BuiltProjection("x", "EUR", "0.00", null, true, null, null, null,
				null, null, null, null, "0.00", List.of(), List.of(), List.of(), unavailable);
	}

	@Test
	@DisplayName("the projection fires at 23:15 Berlin with no contribution, behind P&L and volume")
	void projectionFollowsVolume() {
		when(this.reports.buildProjectionReport(null)).thenReturn(projected(null));
		ReportScheduleService service = service(evening(true, true, true), at(23, 14, 30));

		assertThat(service.runDue(at(23, 15, 0)))
				.containsExactly(Kind.PNL, Kind.VOLUME, Kind.PROJECTION);
		InOrder order = inOrder(this.reports);
		order.verify(this.reports).buildPnlReport();
		order.verify(this.reports).buildVolumeReport();
		order.verify(this.reports).buildProjectionReport(null);
		// Token-free and silent: no model run, so nothing reaches a chat.
		verifyNoInteractions(this.backend);
		assertThat(service.lines(at(23, 16, 0)).stream()
				.filter(line -> "projection".equals(line.kind())).findFirst().orElseThrow()
				.last().text()).isEqualTo("generated");
	}

	@Test
	@DisplayName("the projection has its own switch")
	void projectionHasItsOwnSwitch() {
		when(this.reports.buildProjectionReport(null)).thenReturn(projected(null));

		ReportScheduleService off = service(evening(true, true, false), at(23, 14, 30));
		assertThat(off.runDue(at(23, 15, 0))).doesNotContain(Kind.PROJECTION);
		verify(this.reports, never()).buildProjectionReport(null);

		ReportScheduleService only = service(evening(false, false, true), at(23, 14, 30));
		assertThat(only.runDue(at(23, 15, 0))).containsExactly(Kind.PROJECTION);
	}

	@Test
	@DisplayName("no projection is generated at the weekend")
	void noProjectionAtTheWeekend() {
		ZonedDateTime saturday = at(23, 14, 30).plusDays(5);
		ReportScheduleService service = service(evening(false, false, true), saturday);

		assertThat(service.runDue(saturday.plusSeconds(30))).isEmpty();
		verify(this.reports, never()).buildProjectionReport(null);
	}

	@Test
	@DisplayName("a projection without the broker's total is recorded as failed, with the reason")
	void projectionWithoutTotalIsAFailure() {
		when(this.reports.buildProjectionReport(null))
				.thenReturn(projected("The broker did not supply the account's total value."));
		ReportScheduleService service = service(evening(false, false, true), at(23, 14, 30));

		service.runDue(at(23, 15, 0));

		assertThat(service.lines(at(23, 16, 0)).stream()
				.filter(line -> "projection".equals(line.kind())).findFirst().orElseThrow()
				.last().text())
				.startsWith("failed: ").contains("total value");
	}

	@Test
	@DisplayName("the cash flow report fires at 23:15 Berlin, queued behind the other three")
	void cashFlowFollowsTheProjection() {
		when(this.reports.buildProjectionReport(null)).thenReturn(projected(null));
		ReportScheduleService service = service(evening(true, true, true, true), at(23, 14, 30));

		assertThat(service.runDue(at(23, 15, 0)))
				.containsExactly(Kind.PNL, Kind.VOLUME, Kind.PROJECTION, Kind.CASH_FLOW);
		InOrder order = inOrder(this.reports, this.cashFlow);
		order.verify(this.reports).buildPnlReport();
		order.verify(this.reports).buildVolumeReport();
		order.verify(this.reports).buildProjectionReport(null);
		order.verify(this.cashFlow).build();
		// Token-free and silent: no model run, so nothing reaches a chat.
		verifyNoInteractions(this.backend);
		assertThat(lastOutcome(service, "cash_flow")).isEqualTo("generated");
	}

	@Test
	@DisplayName("the cash flow report has its own switch")
	void cashFlowHasItsOwnSwitch() {
		ReportScheduleService volumeOnly = service(evening(false, true, false, false),
				at(23, 14, 30));
		assertThat(volumeOnly.runDue(at(23, 15, 0))).containsExactly(Kind.VOLUME);
		verify(this.cashFlow, never()).build();

		ReportScheduleService only = service(evening(false, false, false, true), at(23, 14, 30));
		assertThat(only.runDue(at(23, 15, 0))).containsExactly(Kind.CASH_FLOW);
		verify(this.cashFlow).build();
	}

	/** Only the earnings reaction report, on its shipped 23:05, or off. */
	private static ScheduledReportsProperties reactionOnly(boolean on) {
		return new ScheduledReportsProperties("0 * * * * *",
				new ScheduledReportsProperties.Schedule(true, List.of("0 15 23 * * MON-FRI")),
				new ScheduledReportsProperties.Schedule(false, null),
				new ScheduledReportsProperties.Schedule(false, null),
				new ScheduledReportsProperties.Schedule(false, null),
				new ScheduledReportsProperties.PortfolioSchedule(false, null, false),
				new ScheduledReportsProperties.Schedule(false, null),
				new ScheduledReportsProperties.Schedule(false, null),
				new ScheduledReportsProperties.Schedule(on, List.of("0 5 23 * * MON-FRI")), null, null, MODELS);
	}

	@Test
	@DisplayName("the earnings reaction report fires after the 23:00 close, token-free and silent")
	void reactionFiresAfterTheClose() {
		ReportScheduleService service = service(reactionOnly(true), at(22, 59, 30));

		assertThat(service.runDue(at(23, 0, 0))).isEmpty();
		assertThat(service.runDue(at(23, 5, 0))).containsExactly(Kind.EARNINGS_REACTION);
		verify(this.reactions).build();
		verifyNoInteractions(this.backend);
		assertThat(lastOutcome(service, "earnings_reaction")).isEqualTo("generated");
	}

	@Test
	@DisplayName("the earnings reaction report has its own switch")
	void reactionHasItsOwnSwitch() {
		ReportScheduleService service = service(reactionOnly(false), at(23, 4, 30));

		assertThat(service.runDue(at(23, 15, 0))).containsExactly(Kind.PNL);
		verify(this.reactions, never()).build();
	}

	@Test
	@DisplayName("the earnings reaction report is one file, rewritten across days")
	void reactionIsOneFile() {
		this.archive.write(Kind.EARNINGS_REACTION, DAY, "monday");
		this.archive.write(Kind.EARNINGS_REACTION, DAY.plusDays(1), "tuesday");

		assertThat(this.archive.list(Kind.EARNINGS_REACTION)).singleElement()
				.satisfies(stored -> assertThat(stored.name()).isEqualTo("Earnings Reaction.html"));
	}

	@Test
	@DisplayName("no cash flow report is generated at the weekend")
	void noCashFlowAtTheWeekend() {
		ZonedDateTime saturday = at(23, 14, 30).plusDays(5);
		ReportScheduleService service = service(evening(false, false, false, true), saturday);

		assertThat(service.runDue(saturday.plusSeconds(30))).isEmpty();
		verify(this.cashFlow, never()).build();
	}

	@Test
	@DisplayName("the volume report has its own switch, independent of the P&L's")
	void volumeHasItsOwnSwitch() {
		ReportScheduleService pnlOnly = service(evening(true, false), at(23, 14, 30));
		assertThat(pnlOnly.runDue(at(23, 15, 0))).containsExactly(Kind.PNL);
		verify(this.reports, never()).buildVolumeReport();

		ReportScheduleService volumeOnly = service(evening(false, true), at(23, 14, 30));
		assertThat(volumeOnly.runDue(at(23, 15, 0))).containsExactly(Kind.VOLUME);
		verify(this.reports).buildVolumeReport();
	}

	@Test
	@DisplayName("a report already written after its firing time is not generated again")
	void alreadyWrittenIsSkipped() throws Exception {
		ReportScheduleService service = service(schedule(true, false, false, false),
				at(23, 14, 0));
		written(Kind.PNL, at(23, 15, 20));

		service.runDue(at(23, 16, 0));

		verify(this.reports, never()).buildPnlReport();
		assertThat(lastOutcome(service, "pnl")).isEqualTo("already written");
	}

	@Test
	@DisplayName("a morning report does not suppress the evening firing")
	void morningReportDoesNotSuppress() throws Exception {
		ReportScheduleService service = service(schedule(true, false, false, false),
				at(23, 14, 0));
		written(Kind.PNL, at(10, 0, 0));
		writesWhenBuilt(Kind.PNL, at(23, 15, 1));

		service.runDue(at(23, 15, 0));

		verify(this.reports).buildPnlReport();
	}

	@Test
	@DisplayName("times are Berlin wall time on both sides of the October clock change")
	void followsBerlinDaylightSaving() {
		CronExpression pnl = CronExpression.parse("0 15 23 * * MON-FRI");

		// Friday 23.10.2026 is summer time; Monday 26.10.2026, after the change, is winter time.
		ZonedDateTime summer = ReportScheduleService.latestFiring(pnl,
				ZonedDateTime.of(LocalDateTime.of(2026, 10, 23, 23, 0), BERLIN),
				ZonedDateTime.of(LocalDateTime.of(2026, 10, 23, 23, 30), BERLIN)).orElseThrow();
		ZonedDateTime winter = ReportScheduleService.latestFiring(pnl,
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

		assertThat(ReportScheduleService.latestFiring(crons, at(7, 0, 0), at(8, 0, 0)))
				.contains(at(7, 45, 0));
		assertThat(ReportScheduleService.latestFiring(crons, at(8, 0, 0), at(23, 10, 0)))
				.contains(at(23, 5, 0));
		assertThat(ReportScheduleService.latestFiring(crons, at(7, 0, 0), at(23, 10, 0)))
				.contains(at(23, 5, 0));
		assertThat(ReportScheduleService.latestFiring(crons, at(8, 0, 0), at(23, 0, 0))).isEmpty();
	}

	// --- model-backed runs ---

	private void marketRunWrites(ZonedDateTime when) {
		when(this.backend.answer(anyString(), isNull(), any())).thenAnswer(invocation -> {
			written(Kind.MARKET, when);
			return new AnswerBackendService.Answer("wrote it", AnswerBackendService.Usage.NONE,
					"session-1", false);
		});
	}

	private ReportScheduleService marketAt2229() {
		return service(schedule(false, false, false, true), at(22, 29, 0));
	}

	private String lastOutcome(ReportScheduleService service, String kind) {
		return service.lines(at(22, 31, 0)).stream().filter(line -> kind.equals(line.kind()))
				.findFirst().orElseThrow().last().text();
	}

	@Test
	@DisplayName("a market run that writes its file is generated, audited, and never resumes chat")
	void marketRunWritesItsFile() {
		ReportScheduleService service = marketAt2229();
		marketRunWrites(at(22, 29, 0));

		service.runDue(at(22, 30, 0));

		assertThat(lastOutcome(service, "market")).isEqualTo("generated");
		ArgumentCaptor<ChatAuditService.Entry> entry =
				ArgumentCaptor.forClass(ChatAuditService.Entry.class);
		verify(this.audit).record(entry.capture(), any());
		assertThat(entry.getValue().exchangeId()).isEqualTo("scheduled-market-2026-09-28");
		assertThat(entry.getValue().chatId()).isNull();
		assertThat(entry.getValue().question()).contains("report_market")
				.contains("Do not call report_send");
		verify(this.backend).answer(anyString(), isNull(), any());
	}

	@Test
	@DisplayName("a market run that writes nothing fails, and no substitute is written")
	void marketRunWithoutAFileFails() {
		ReportScheduleService service = marketAt2229();
		when(this.backend.answer(anyString(), isNull(), any())).thenReturn(new AnswerBackendService.Answer(
				"done!", AnswerBackendService.Usage.NONE, null, false, List.of("WebSearch")));

		service.runDue(at(22, 30, 0));

		assertThat(lastOutcome(service, "market"))
				.startsWith("failed: the run ended without writing the report")
				.contains("refused WebSearch");
		assertThat(this.root.resolve(this.archive.filenameFor(Kind.MARKET, DAY))).doesNotExist();
	}

	@Test
	@DisplayName("a backend failure is recorded as the market brief's outcome")
	void backendFailureIsRecorded() {
		ReportScheduleService service = marketAt2229();
		when(this.backend.answer(anyString(), isNull(), any()))
				.thenThrow(new BackendException("timed out after 10m"));

		service.runDue(at(22, 30, 0));

		assertThat(lastOutcome(service, "market")).isEqualTo("failed: timed out after 10m");
		verify(this.audit).record(any(), any());
	}

	@Test
	@DisplayName("an unavailable provider fails the market brief without running anything")
	void unavailableProviderFailsMarket() {
		ReportScheduleService service = marketAt2229();
		when(this.providers.unavailableReason("claude")).thenReturn(Optional.of("not signed in"));

		service.runDue(at(22, 30, 0));

		assertThat(lastOutcome(service, "market"))
				.isEqualTo("failed: the claude provider is unavailable: not signed in");
		verifyNoInteractions(this.backend, this.audit);
	}

	/** The market brief at 22:30 with the reports' provider named. */
	private ReportScheduleService marketOn(String provider) {
		return marketOn(provider, null);
	}

	private ReportScheduleService marketOn(String provider, ScheduledReportsProperties.Effort effort) {
		ScheduledReportsProperties market = schedule(false, false, false, true);
		return service(new ScheduledReportsProperties(market.tick(), market.pnl(), market.volume(),
				market.projection(), market.cashFlow(), market.portfolio(), market.market(),
				market.alerts(), market.earningsReaction(), provider, effort, MODELS), at(22, 29, 0));
	}

	@Test
	@DisplayName("the reports' effort reaches the run")
	void effortReachesTheRun() {
		when(this.backend.answer(anyString(), isNull(), any())).thenAnswer(invocation -> {
			written(Kind.MARKET, at(22, 29, 0));
			return new AnswerBackendService.Answer("wrote it", AnswerBackendService.Usage.NONE,
					null, false);
		});
		ReportScheduleService service = marketOn(null, ScheduledReportsProperties.Effort.HIGH);

		service.runDue(at(22, 30, 0));

		assertThat(lastOutcome(service, "market")).isEqualTo("generated");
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
			written(Kind.MARKET, at(22, 29, 0));
			return new AnswerBackendService.Answer("wrote it", AnswerBackendService.Usage.NONE,
					null, false);
		});
		ReportScheduleService service = marketOn(" antigravity ");

		service.runDue(at(22, 30, 0));

		assertThat(lastOutcome(service, "market")).isEqualTo("generated");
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
		ReportScheduleService service = marketOn("gemni");

		service.runDue(at(22, 30, 0));

		assertThat(lastOutcome(service, "market")).isEqualTo(
				"failed: the gemni provider is unavailable: no provider named \"gemni\" is configured");
		verifyNoInteractions(this.backend, this.audit);
	}

	@Test
	@DisplayName("a provider with no report model fails the run, naming the key")
	void unmodelledProviderFailsMarket() {
		ScheduledReportsProperties market = schedule(false, false, false, true);
		ReportScheduleService service = service(new ScheduledReportsProperties(market.tick(),
				market.pnl(), market.volume(), market.projection(), market.cashFlow(),
				market.portfolio(), market.market(), market.alerts(), market.earningsReaction(),
				null, null, Map.of("antigravity", new ScheduledReportsProperties.ReportProvider(
						"gemini-pro"))), at(22, 29, 0));

		service.runDue(at(22, 30, 0));

		assertThat(lastOutcome(service, "market")).isEqualTo("failed: no report model for the "
				+ "claude provider under agent.scheduled-reports.providers");
		verifyNoInteractions(this.backend, this.audit);
	}

	@Test
	@DisplayName("startup refuses a configured provider that has no report model")
	void startupNamesTheUnmodelledProvider() {
		when(this.providers.names()).thenReturn(List.of("antigravity", "claude", "codex"));

		assertThatThrownBy(() -> service(schedule(false, false, false, true), at(22, 29, 0)))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("names no model for codex;");
	}

	@Test
	@DisplayName("failed portfolio research falls back to the brief without it")
	void portfolioResearchFallsBack() {
		ReportScheduleService service = service(schedule(false, true, true, false),
				at(7, 59, 0));
		when(this.providers.unavailableReason("claude")).thenReturn(Optional.of("not signed in"));

		service.runDue(at(8, 0, 0));

		verify(this.reports).buildPortfolioReport(null);
		assertThat(lastOutcome(service, "portfolio"))
				.isEqualTo("fell back to no research: the claude provider is unavailable: "
						+ "not signed in");
	}

	@Test
	@DisplayName("successful portfolio research writes no second, research-free brief")
	void portfolioResearchSucceeds() {
		ReportScheduleService service = service(schedule(false, true, true, false),
				at(7, 59, 0));
		when(this.backend.answer(anyString(), isNull(), any())).thenAnswer(invocation -> {
			written(Kind.PORTFOLIO, at(7, 59, 0));
			return new AnswerBackendService.Answer("ok", AnswerBackendService.Usage.NONE, null,
					false);
		});

		service.runDue(at(8, 0, 0));

		verify(this.reports, never()).buildPortfolioReport(any());
		assertThat(lastOutcome(service, "portfolio")).isEqualTo("generated with research");
	}

	@Test
	@DisplayName("one kind failing does not cost the kinds after it in the same tick")
	void oneFailureDoesNotStopTheRest() throws Exception {
		ScheduledReportsProperties properties = new ScheduledReportsProperties("0 * * * * *",
				new ScheduledReportsProperties.Schedule(true, List.of("0 30 22 * * MON-FRI")),
				new ScheduledReportsProperties.Schedule(false, null),
				new ScheduledReportsProperties.Schedule(false, null),
				new ScheduledReportsProperties.Schedule(false, null),
				new ScheduledReportsProperties.PortfolioSchedule(false, null, false),
				new ScheduledReportsProperties.Schedule(true, List.of("0 30 22 * * MON-FRI")),
				new ScheduledReportsProperties.Schedule(false, null),
				new ScheduledReportsProperties.Schedule(false, null), null, null, MODELS);
		ReportScheduleService service = service(properties, at(22, 29, 0));
		when(this.reports.buildPnlReport()).thenThrow(new IllegalStateException("broker down"));
		marketRunWrites(at(22, 29, 0));

		service.runDue(at(22, 30, 0));

		assertThat(lastOutcome(service, "pnl")).isEqualTo("failed: broker down");
		assertThat(lastOutcome(service, "market")).isEqualTo("generated");
	}

	@Test
	@DisplayName("status names every kind: its next firing, or that it is off")
	void statusLines() {
		ReportScheduleService service = service(schedule(true, true, true, false), at(9, 0, 0));

		List<ReportScheduleService.Line> lines = service.lines(at(9, 0, 0));

		assertThat(lines).extracting(ReportScheduleService.Line::kind)
				.containsExactly("portfolio", "pnl", "volume", "projection", "cash_flow", "market",
						"alerts", "earnings_reaction");
		assertThat(lines.get(1).next()).isEqualTo(at(23, 15, 0));
		assertThat(lines.get(0).next()).isEqualTo(at(8, 0, 0).plusDays(1));
		assertThat(lines.get(5).enabled()).isFalse();
		assertThat(lines.get(5).next()).isNull();
		assertThat(lines).allSatisfy(line -> assertThat(line.last()).isNull());
	}

	@Test
	@DisplayName("status can be read while a model run holds the tick")
	void statusIsNotBlockedByAModelRun() {
		ReportScheduleService service = marketAt2229();
		when(this.backend.answer(anyString(), isNull(), any())).thenAnswer(invocation -> {
			// Another thread, as the background_status tool would be: it must not wait for us.
			var read = java.util.concurrent.CompletableFuture
					.supplyAsync(() -> service.lines(at(22, 30, 30)));
			assertThat(read.get(2, java.util.concurrent.TimeUnit.SECONDS)).hasSize(8);
			written(Kind.MARKET, at(22, 29, 0));
			return new AnswerBackendService.Answer("ok", AnswerBackendService.Usage.NONE, null,
					false);
		});

		service.runDue(at(22, 30, 0));

		assertThat(lastOutcome(service, "market")).isEqualTo("generated");
	}

	@Test
	@DisplayName("a researched run whose brief carries no research says so")
	void researchedRunWithoutResearchSaysSo() {
		ReportScheduleService service = service(schedule(false, true, true, false),
				at(7, 59, 0));
		when(this.backend.answer(anyString(), isNull(), any())).thenAnswer(invocation -> {
			Path file = this.archive.write(Kind.PORTFOLIO, DAY,
					"<div class=\"omitted\">No research was supplied</div>");
			Files.setLastModifiedTime(file, FileTime.from(at(7, 59, 0).toInstant()));
			return new AnswerBackendService.Answer("ok", AnswerBackendService.Usage.NONE, null,
					false);
		});

		service.runDue(at(8, 0, 0));

		assertThat(lastOutcome(service, "portfolio"))
				.isEqualTo("generated without research: the model supplied none");
	}

	@Test
	@DisplayName("a model-backed prompt opens with the Berlin and New York time of the run")
	void promptCarriesTheTime() {
		ReportScheduleService service = service(schedule(false, false, false, false),
				at(16, 30, 0));

		String prompt = service.withTime(ReportScheduleService.MARKET_PROMPT);

		// 16:30 in Berlin on 28.09.2026 is 10:30 in New York: an hour into the US session.
		assertThat(prompt).startsWith("It is Monday 28 September 2026, 16:30 in Berlin, which is "
				+ "Monday 28 September 2026, 10:30 in New York.\n")
				.endsWith(ReportScheduleService.MARKET_PROMPT);
	}

	@Test
	@DisplayName("each report is a job of its own on the Jobs page, described by push and kept with its outcome")
	void eachReportIsItsOwnJob() {
		ReportScheduleService service = service(schedule(true, false, false, false), at(23, 14, 0));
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
				Clock.fixed(at(23, 16, 0).toInstant(), ZoneId.of("UTC")), store,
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

			assertThat(service.runDue(at(23, 16, 0))).containsExactly(Kind.PNL);

			assertThat(kept).singleElement().satisfies(run -> {
				assertThat(run.job()).isEqualTo("report.pnl");
				assertThat(run.outcome()).isEqualTo("ok");
				assertThat(run.note()).isEqualTo("generated");
			});
			assertThat(monitor.jobs()).hasSize(Kind.values().length)
					.anySatisfy(job -> {
						assertThat(job.name()).isEqualTo("💹 P/L report");
						assertThat(job.state()).isEqualTo("ok");
						assertThat(job.schedule()).isEqualTo("cron 0 15 23 * * MON-FRI");
					})
					.anySatisfy(job -> {
						assertThat(job.key()).isEqualTo("report.volume");
						assertThat(job.state()).isEqualTo("off");
					});
		}
		finally {
			monitor.destroy();
		}
	}
}
