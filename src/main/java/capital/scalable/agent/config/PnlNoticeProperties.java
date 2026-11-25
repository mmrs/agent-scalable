package capital.scalable.agent.config;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.time.DayOfWeek;
import java.util.List;
import java.util.Objects;

import capital.scalable.agent.reports.model.Granularity;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * The day's realized profit or loss, pushed once the market has closed.
 *
 * <p>Unlike every other pushed message this one may carry a euro figure, which is why
 * {@link #amounts} exists as a switch rather than as a constant.
 *
 * <p>Verdict alerts are redacted for a lock screen by {@code AlertTextService}, which holds no
 * flag at all; this notice is the one the user asked to see the number in.
 */
@Validated
@ConfigurationProperties(prefix = "agent.pnl-notice")
public record PnlNoticeProperties(

		@NotNull(message = "agent.pnl-notice.enabled is required")
		Boolean enabled,

		/**
		 * The days it fires, in the market's zone.
		 *
		 * <p>The market week: a Saturday notice reports the Friday it already reported, and a
		 * daily message that is usually empty is one that stops being read.
		 */
		@NotEmpty(message = "agent.pnl-notice.days is required")
		List<DayOfWeek> days,

		/**
		 * Whether the figure itself travels to Telegram.
		 *
		 * <p>False sends the same notice without any amount — the day is named as a profit or a
		 * loss and the sale count stands, which is what a lock screen shows for a verdict alert.
		 */
		@NotNull(message = "agent.pnl-notice.amounts is required")
		Boolean amounts,

		/**
		 * Whether a day with no sales is still announced.
		 *
		 * <p>True by default so silence stays diagnostic: an agent that says nothing on a quiet
		 * day and nothing on a dead scheduler says the same thing twice.
		 */
		@NotNull(message = "agent.pnl-notice.when-nothing-sold is required")
		Boolean whenNothingSold,

		/**
		 * The longer periods the notice reports when they close, beside the day it always reports.
		 *
		 * <p>A period closes on the last configured trading day inside it — the last Friday of a
		 * week, the last weekday of a month. Exchange holidays are not known here, so a holiday on
		 * that day moves the line a day early rather than losing it.
		 *
		 * <p>WEEK, MONTH or YEAR; DAY is refused, as the day is always the first line.
		 */
		@NotNull(message = "agent.pnl-notice.closes is required (empty for none)")
		List<Granularity> closes,

		/**
		 * The running period reported beside the day — month-to-date, year-to-date.
		 *
		 * <p>Context rather than a result, so it gives way on the day that same period closes:
		 * the {@link #closes} line then states the identical total as a result, and the message
		 * would otherwise carry the number twice under two names.
		 *
		 * <p>WEEK, MONTH or YEAR. DAY would restate the day line above it.
		 */
		@NotNull(message = "agent.pnl-notice.running is required")
		Granularity running) {

	public PnlNoticeProperties {
		// Rejected at bind time rather than documented: DAY names the same period the day line
		// above it already states, and prints its raw ISO key because no label is written for it.
		if (Granularity.DAY.equals(running)) {
			throw new IllegalArgumentException(
					"agent.pnl-notice.running must be WEEK, MONTH or YEAR, not DAY: "
							+ "the day is already the line above it");
		}
		if (Objects.nonNull(closes) && closes.contains(Granularity.DAY)) {
			throw new IllegalArgumentException(
					"agent.pnl-notice.closes takes WEEK, MONTH or YEAR, not DAY: "
							+ "the day is already the notice's first line");
		}
	}

	public boolean isEnabled() {
		return Boolean.TRUE.equals(this.enabled);
	}

	public boolean carriesAmounts() {
		return Boolean.TRUE.equals(this.amounts);
	}

	public boolean announcesQuietDays() {
		return Boolean.TRUE.equals(this.whenNothingSold);
	}
}
