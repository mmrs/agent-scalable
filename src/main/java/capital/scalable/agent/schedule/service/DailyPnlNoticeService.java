package capital.scalable.agent.schedule.service;

import org.springframework.scheduling.support.CronExpression;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;
import capital.scalable.agent.schedule.repository.CycleStateRepository;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.Month;
import java.time.ZonedDateTime;
import java.time.format.TextStyle;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;

import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.broker.service.TradeNormaliserService;
import capital.scalable.agent.chat.service.AlertDeliveryService;
import capital.scalable.agent.config.PnlNoticeProperties;
import capital.scalable.agent.engine.service.RealizedLedgerService;
import capital.scalable.agent.reports.model.Granularity;
import capital.scalable.agent.reports.model.PnlReport;

import org.springframework.scheduling.annotation.Scheduled;

/**
 * Says what the day realized, once the market has closed.
 *
 * <p>The figure is the newest Daily row of the P&amp;L report, taken from {@link PnlReport} rather
 * than summed here: the pushed notice and the rendered page must not be able to disagree about a
 * number the user reads in both.
 *
 * <p>The figure costs no broker call: the FIFO ledger is computed over the cached trade history
 * the sync already keeps warm, so a notice that fires while the broker is rate-limited still
 * arrives with its number. The session stamp is the one probe it spends.
 *
 * <p>It fires after the close rather than on it because a fill reaches this ledger on the next
 * trade sync, not at the bell — {@code filled} already counts, so the wait is the sync interval and
 * not settlement.
 */
@Slf4j
@RequiredArgsConstructor
public class DailyPnlNoticeService {

	private final TradeNormaliserService trades;

	private final RealizedLedgerService ledger;

	private final AlertDeliveryService delivery;

	/** Read at each run, so changed days, amounts or quiet-day notices apply to the next one. */
	private final Supplier<PnlNoticeProperties> properties;

	private final Clock clock;

	private final ZoneId zone;

	/**
	 * The market's own close, from {@code agent.market-hours.close}.
	 *
	 * <p>The gate, not the trigger — the cron is. It is what makes the boot tick safe: a restart
	 * at noon must not announce a day that is still trading. Read at each run, like the monitor's.
	 */
	private final Supplier<LocalTime> closesAt;

	private final String currency;

	private final CycleStateRepository stamps;

	/** When the notice is due; a start earlier in the evening waits for it, and so for the last sync. */
	private final String cron;

	/** Fixed values, for a test. */
	public DailyPnlNoticeService(TradeNormaliserService trades,
			RealizedLedgerService ledger, AlertDeliveryService delivery, PnlNoticeProperties properties,
			Clock clock, ZoneId zone, LocalTime closesAt, String currency, CycleStateRepository stamps, String cron) {
		this(trades, ledger, delivery, () -> properties, clock, zone, () -> closesAt, currency, stamps, cron);
	}

	/**
	 * The day already announced, so a second tick cannot repeat it. Stored too, for a restart later
	 * the same evening; held here so a failed write cannot repeat it either.
	 */
	private LocalDate lastAnnounced;

	@Scheduled(cron = "${agent.pnl-notice.cron}")
	@SchedulerLock(name = "pnl-notice-tick")
	public void tick() {
		try {
			runIfDue(ZonedDateTime.now(this.clock).withZoneSameInstant(this.zone));
		}
		catch (RuntimeException ex) {
			// A throwing scheduled task is never rescheduled, which would end the notice with no
			// signal beyond an absence of messages.
			log.error("Daily P/L notice failed", ex);
		}
	}

	/**
	 * Sends the day's notice when {@code now} falls on a configured day, and reports whether it
	 * did.
	 *
	 * <p>The day reported is the clock's own date — UTC, like the P&amp;L report's — while the
	 * weekday gate reads the market's zone.
	 *
	 * <p>The two agree for any firing time before 02:00 Berlin; a cron moved past midnight UTC
	 * would report the previous day, and that is the constraint on moving it.
	 */
	synchronized boolean runIfDue(ZonedDateTime now) {
		if (!this.properties.get().isEnabled()) {
			return false;
		}
		if (!this.properties.get().days().contains(now.getDayOfWeek())) {
			return false;
		}
		if (now.toLocalTime().isBefore(this.closesAt.get())) {
			// The boot tick's whole reason to be harmless: before the close there is a session
			// still running, and a day's realized figure is not final until it is over.
			return false;
		}
		if (!isDue(now)) {
			return false;
		}
		LocalDate day = LocalDate.now(this.clock);
		if (day.equals(this.lastAnnounced) || this.stamps.lastPnlNotice()
				.map(at -> LocalDate.ofInstant(at, this.clock.getZone())).filter(day::equals).isPresent()) {
			return false;
		}

		// Resolved once and passed to both: a second probe can disagree with the first, and the
		// header would then stamp a mode the figure beneath it was not read under.
		Optional<String> text = compose(report(day),
				this.properties.get().carriesAmounts(), this.properties.get().announcesQuietDays(),
				closing(now.toLocalDate(), this.properties.get().days(), this.properties.get().closes()),
				this.properties.get().running());
		if (text.isEmpty()) {
			// A quiet day the user chose not to hear about. Recorded as announced regardless, so
			// a second tick does not recompute the same nothing.
			announced(day);
			return false;
		}

		AlertDeliveryService.Result result = this.delivery.notifyOperationalHtml(text.get());
		if (result.failed() > 0) {
			// Not marked announced: a send that threw is the one case worth another attempt, and
			// the next tick — or a restart before midnight — is the only one that will come.
			log.warn("Daily P/L notice failed to send ({} failed); the day stays unannounced",
					result.failed());
			return false;
		}
		announced(day);
		if (result.sent() == 0) {
			// Deliberately not carried — no chat configured, or an unauthorised one. Nothing to
			// retry, so the day is closed rather than reattempted every restart.
			log.info("Daily P/L notice was not delivered: no authorised chat");
			return false;
		}
		return true;
	}

	private void announced(LocalDate day) {
		this.lastAnnounced = day;
		this.stamps.recordPnlNotice(this.clock.instant());
	}

	/** Whether today's scheduled time has come; never, where the timer is off. */
	private boolean isDue(ZonedDateTime now) {
		if (ScheduledTaskRegistrar.CRON_DISABLED.equals(this.cron)) {
			return false;
		}
		ZonedDateTime due = CronExpression.parse(this.cron)
				.next(now.toLocalDate().atStartOfDay(this.zone).minusNanos(1));
		// A second's grace: a timer may fire a moment early.
		return Objects.nonNull(due) && !now.plusSeconds(1).isBefore(due);
	}

	/**
	 * The day's own ledger, built the way the report tool builds it and rendered by nothing.
	 *
	 * <p>The session mode is UNKNOWN because nothing reads it: no badge is rendered from this
	 * report, and probing the CLI to fill a field no message prints would spend an `sc` call in
	 * the minute the socket cuts mains.
	 */
	private PnlReport report(LocalDate day) {
		TradeNormaliserService.CachedLedger cached = this.trades.cachedForLedger();
		RealizedLedgerService.Report computed = this.ledger.compute(
				cached.trades(), this.currency, cached.taxes());
		return PnlReport.from(day, LocalTime.now(this.clock), SessionMode.UNKNOWN, "MONITOR",
				computed, 0);
	}

	/**
	 * The message, or nothing when there is nothing to say.
	 *
	 * <p>Public so the pushed-message inventory in {@code safety/} sends the real text rather than
	 * a sample of it.
	 *
	 * @param amounts whether the figures travel. False keeps the shape and drops every number but
	 *     the sale count — the redaction verdict alerts apply unconditionally, offered here as a
	 *     choice because this notice exists to carry the amount
	 * @param whenNothingSold whether a day with no sales is announced at all
	 * @param closing the longer periods ending today, each given its own line — see
	 *     {@link #closing(LocalDate, List, List)}
	 * @param running the period the day is read against — month-to-date, year-to-date — from
	 *     {@code agent.pnl-notice.running}
	 */
	public static Optional<String> compose(PnlReport pnl, boolean amounts,
			boolean whenNothingSold, List<Granularity> closing,
			Granularity running) {
		Optional<PnlReport.ByPeriod> today = pnl.today();
		if (today.isEmpty() && !whenNothingSold) {
			return Optional.empty();
		}

		// No session stamp: no recurring alert this agent pushes carries one — not a verdict,
		// a watchlist move, the digest or the power warning. Only the deploy notice does.
		//
		// HTML, so it goes out through notifyOperationalHtml and nothing else — the bare
		// sendMessage would deliver the tags as literal angle brackets. Only the heading is
		// tagged; the lines below are figures and month names, with no & or < to escape.
		StringBuilder text = new StringBuilder("<b>💰 Market close — today's realized P/L</b>");

		if (today.isEmpty()) {
			text.append("\n⚪ No sales today — nothing realized.");
			appendRunning(text, pnl, amounts, closing, running);
			appendClosing(text, pnl, amounts, closing);
			return Optional.of(text.toString());
		}

		PnlReport.ByPeriod day = today.get();
		String sales = day.sales() == 1 ? "1 sale" : day.sales() + " sales";
		// Three directions, not two: sales that net exactly zero are neither a profit nor a loss,
		// and the redacted form has no figure to correct the reading with.
		int direction = day.gain().signum();
		text.append('\n').append(switch (direction) {
			case -1 -> "📉 ";
			case 0 -> "⚪ ";
			default -> "📈 ";
		});
		text.append(amounts ? money(day.gain(), pnl.currencySign()) + " over " + sales
				: switch (direction) {
					case -1 -> "A losing day over " + sales;
					case 0 -> "A flat day over " + sales;
					default -> "A profit day over " + sales;
				});

		if (day.taxedSales() < day.sales()) {
			// The one line that is not a figure, and the reason it survived the cut to two: the
			// broker's per-sale tax lands after the fill, so a day carrying unreported sales is a
			// number that can restate itself later with no new trades. Unknown, never zero.
			text.append("\n⚠️ Tax not yet reported for ")
					.append(day.sales() - day.taxedSales()).append(" of ").append(sales);
		}
		appendRunning(text, pnl, amounts, closing, running);
		appendClosing(text, pnl, amounts, closing);
		return Optional.of(text.toString());
	}

	/**
	 * The period the day is read against, as a running total.
	 *
	 * <p>Called from both branches, quiet day included: the month a day sits in is what makes a
	 * day with no sales worth reading, and it used to be lost to an early return.
	 *
	 * <p>Context rather than a result, so it gives way when that same period is closing — the
	 * {@link #appendClosing} line then states the identical total as a result.
	 *
	 * <p>Absent, never zero, when no sale has landed in the period at all: a month that has not
	 * traded has no row, and printing zero would claim it had.
	 *
	 * <p>Printed even on the month's first trading day, where it restates the day's own figure:
	 * the user asked for these two lines and no case variation, and a line that comes and goes
	 * is the variation they asked to be rid of.
	 */
	private static void appendRunning(StringBuilder text, PnlReport pnl, boolean amounts,
			List<Granularity> closing, Granularity running) {
		if (!amounts || closing.contains(running)) {
			return;
		}
		pnl.current(running).ifPresent(period -> text.append("\n📅 ")
				.append(label(running, period.key())).append(" so far: ")
				.append(money(period.gain(), pnl.currencySign())));
	}

	/** One line per period ending today, longest last, so the biggest number reads last. */
	private static void appendClosing(StringBuilder text, PnlReport pnl, boolean amounts,
			List<Granularity> closing) {
		for (Granularity granularity : ORDER) {
			if (!closing.contains(granularity)) {
				continue;
			}
			pnl.current(granularity).ifPresent(period -> {
				String sales = period.sales() == 1 ? "1 sale" : period.sales() + " sales";
				text.append("\n🏁 ").append(label(granularity, period.key())).append(" closed: ")
						.append(amounts
								? money(period.gain(), pnl.currencySign()) + " over " + sales
								: directionOf(period.gain()) + " over " + sales);
			});
		}
	}

	/** Longest last, and the order the lines are written in whatever order they were configured. */
	private static final List<Granularity> ORDER = List.of(Granularity.WEEK,
			Granularity.MONTH, Granularity.YEAR);

	/**
	 * The period as a person names it: the month by name, the week by its ISO number.
	 *
	 * <p>Built from the report's own key rather than from today's date, so the label can never
	 * name a different period than the figure beside it.
	 */
	private static String label(Granularity granularity, String key) {
		return switch (granularity) {
			case WEEK -> "Week " + key.substring(key.indexOf('W') + 1);
			case MONTH -> Month.of(Integer.parseInt(key.substring(key.indexOf('-') + 1)))
					.getDisplayName(TextStyle.FULL, Locale.UK) + " " + key.substring(0, 4);
			default -> key;
		};
	}

	/**
	 * Which of {@code wanted} end today, given the days this notice runs on.
	 *
	 * <p>A period closes on the last trading day inside it, found by looking at the next one: if
	 * it falls in a different week, month or year, this is the last day of that period.
	 */
	static List<Granularity> closing(LocalDate day, List<DayOfWeek> tradingDays,
			List<Granularity> wanted) {
		if (wanted.isEmpty() || tradingDays.isEmpty()) {
			return List.of();
		}
		LocalDate next = day.plusDays(1);
		while (!tradingDays.contains(next.getDayOfWeek())) {
			next = next.plusDays(1);
		}
		LocalDate following = next;
		return ORDER.stream()
				.filter(wanted::contains)
				.filter(granularity -> !Granularity.keyFor(following, granularity)
						.equals(Granularity.keyFor(day, granularity)))
				.toList();
	}

	/** The redacted wording, shared by the day line and every closing line. */
	private static String directionOf(BigDecimal gain) {
		return switch (gain.signum()) {
			case -1 -> "A losing period";
			case 0 -> "A flat period";
			default -> "A profit period";
		};
	}

	/** Signed, because a day's realized figure is read for its direction before its size. */
	private static String money(BigDecimal amount, String sign) {
		BigDecimal value = Objects.isNull(amount) ? BigDecimal.ZERO : amount;
		return "%s%s%s".formatted(value.signum() < 0 ? "-" : "+", sign,
				String.format(Locale.US, "%,.2f", value.abs()));
	}
}
