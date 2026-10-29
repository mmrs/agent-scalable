package capital.scalable.agent.reports.model;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.market.model.ReportTime;

/**
 * What the price did in the trading days after each report, ready to render.
 *
 * <p>Every figure is computed in {@code EarningsReactionService}; the page formats and adds
 * nothing. Rows are events, not stocks, so one instrument appears once per report.
 *
 * @param tagsAsOf when the sweep the held / watched tags come from completed, in civil time; null
 *     when no sweep has recorded them, in which case every tag reads unknown
 * @param recordStart the oldest date the stored calendar holds, so a short history reads as short
 */
public record EarningsReactionReport(
		LocalDate date,
		LocalTime generatedAt,
		SessionMode sessionMode,
		String agentMode,
		List<Integer> windows,
		int activeUntil,
		List<Event> active,
		List<InstrumentHistory> history,
		Coverage coverage,
		LocalDateTime tagsAsOf,
		LocalDate recordStart) {

	private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd.MM.yyyy");

	private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm");

	/** Active's columns: none past its own limit, since a longer one could only read "not yet". */
	public List<Integer> activeWindows() {
		return this.windows.stream().filter(days -> days <= this.activeUntil).toList();
	}

	public int longestWindow() {
		return this.windows.get(this.windows.size() - 1);
	}

	public String sessionBadge() {
		return this.sessionMode.label();
	}

	/** "generated 23:05 · 31 event(s)". */
	public String dateline() {
		return "generated " + this.generatedAt + " · " + events() + " event(s)";
	}

	public String day(LocalDate date) {
		return Objects.isNull(date) ? "—" : DAY.format(date);
	}

	/** "next 27.01.2027", or a plain "no next date held" — never a date guessed from the cadence. */
	public String next(LocalDate nextReport) {
		return Objects.isNull(nextReport) ? "no next date held" : "next " + DAY.format(nextReport);
	}

	public String tagsLine() {
		return Objects.isNull(this.tagsAsOf)
				? "Held and watched are not known yet: no calendar sweep has recorded them."
				: "Held and watched as of the calendar sweep at " + STAMP.format(this.tagsAsOf) + ".";
	}

	/** Which list the instrument was on at the last sweep. */
	public enum Tag {

		HELD("held"),

		WATCHED("watched"),

		NOT_FOLLOWED("no longer followed"),

		UNKNOWN("status unknown");

		private final String label;

		Tag(String label) {
			this.label = label;
		}

		public String label() {
			return this.label;
		}
	}

	/** One window's answer. Only {@link #MEASURED} carries a figure. */
	public enum State {

		MEASURED(""),

		NOT_YET("not yet"),

		NO_BASE_BAR("no bar at the base close"),

		NO_END_BAR("no bar on the window's last day"),

		SUSPECTED_SPLIT("suspected split in this window");

		private final String reason;

		State(String reason) {
			this.reason = reason;
		}

		public String reason() {
			return this.reason;
		}
	}

	/**
	 * @param endsOn the window's last trading day, the close it is measured to
	 * @param percent null unless {@link State#MEASURED}
	 */
	public record Window(int days, LocalDate endsOn, State state, BigDecimal percent) {

		public boolean measured() {
			return this.state == State.MEASURED;
		}

		/** The figure as shown, one decimal and signed; the state's reason otherwise. */
		public String display() {
			if (!measured()) {
				return this.state.reason();
			}
			return String.format(Locale.US, "%+.1f%%", this.percent.setScale(1, RoundingMode.HALF_UP));
		}

		public String tone() {
			if (!measured()) {
				return "muted";
			}
			int sign = this.percent.setScale(1, RoundingMode.HALF_UP).signum();
			return sign > 0 ? "pos" : sign < 0 ? "neg" : "";
		}
	}

	/**
	 * One measured report.
	 *
	 * @param baseOn the last trading day before the reporting date; every window starts at its close
	 * @param dayOne the first session counted; later than the first one after {@code baseOn} when the
	 *     report landed after the close or at an unknown time
	 * @param spansSessions how many sessions the 1-day window covers, more than one when day 1 is not
	 *     the session right after the base
	 * @param epsCurrency what both EPS figures are in; null when the provider named none
	 * @param epsCheck the estimate and actual against the stock's earlier quarters
	 * @param nextReport the soonest stored reporting date after today, or null when none is held
	 */
	public record Event(String isin, String name, String symbol, Tag tag, LocalDate reportedOn,
			ReportTime time, LocalDate baseOn, BigDecimal baseClose, LocalDate dayOne,
			int spansSessions, BigDecimal epsEstimate, BigDecimal epsActual, String epsCurrency,
			EpsCheck epsCheck, List<Window> windows, LocalDate nextReport) {

		/** An event whose EPS currency is not known. */
		public Event(String isin, String name, String symbol, Tag tag, LocalDate reportedOn,
				ReportTime time, LocalDate baseOn, BigDecimal baseClose, LocalDate dayOne,
				int spansSessions, BigDecimal epsEstimate, BigDecimal epsActual,
				EpsCheck epsCheck, List<Window> windows, LocalDate nextReport) {
			this(isin, name, symbol, tag, reportedOn, time, baseOn, baseClose, dayOne,
					spansSessions, epsEstimate, epsActual, null, epsCheck, windows, nextReport);
		}

		/** False only when a figure is off the stock's own scale; unchecked reads as comparable. */
		public boolean epsComparable() {
			return this.epsCheck != EpsCheck.NOT_COMPARABLE;
		}

		public boolean timingUnknown() {
			return this.time == ReportTime.UNKNOWN;
		}

		public String timeLabel() {
			return switch (this.time) {
				case BEFORE_OPEN -> "before open";
				case DURING_MARKET -> "during market";
				case AFTER_CLOSE -> "after close";
				case UNKNOWN -> "timing unknown";
			};
		}

		public Window window(int days) {
			return this.windows.stream().filter(w -> w.days() == days).findFirst().orElse(null);
		}

		/**
		 * Four places at most: the provider sends binary noise such as 148.94339999999997. Led by
		 * the currency when known, since it is not always the one the stock trades in.
		 */
		public String eps(BigDecimal value) {
			if (Objects.isNull(value)) {
				return "—";
			}
			String figure = value.setScale(4, RoundingMode.HALF_UP).stripTrailingZeros()
					.toPlainString();
			return Objects.isNull(this.epsCurrency) || this.epsCurrency.isBlank() ? figure
					: this.epsCurrency + " " + figure;
		}
	}

	/**
	 * The estimate and actual against the largest actual of the stock's earlier quarters.
	 *
	 * <p>{@code NOT_COMPARABLE} when either is more than the configured ratio above it, which is a
	 * figure on another scale more often than a result; {@code NOT_CHECKED} when fewer earlier
	 * quarters are held than the configured minimum. A fall is never flagged: a collapse in earnings is a real result.
	 */
	public enum EpsCheck {
		CONSISTENT, NOT_COMPARABLE, NOT_CHECKED
	}

	/** One instrument's completed events, newest first. */
	public record InstrumentHistory(String isin, String name, String symbol, Tag tag,
			LocalDate nextReport, List<Event> events) {
	}

	/**
	 * What the page could not use, counted so a short table reads as short for a reason.
	 *
	 * @param setAside entries not measured because a neighbouring entry for the same report was
	 * @param withoutActual measured events whose actual EPS the calendar does not hold
	 * @param epsNotChecked events with an actual but too few earlier quarters to check it against
	 */
	public record Coverage(int setAside, int withoutActual, int unknownTiming, int unavailable,
			int suppressed, int epsNotComparable, int epsNotChecked) {
	}

	public boolean isEmpty() {
		return this.active.isEmpty() && this.history.isEmpty();
	}

	public int events() {
		return this.active.size() + this.history.stream().mapToInt(group -> group.events().size()).sum();
	}
}
