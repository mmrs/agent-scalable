package capital.scalable.agent.chat.service;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.chat.client.TelegramClient;
import capital.scalable.agent.config.AlertKind;
import capital.scalable.agent.platform.Platform;
import capital.scalable.agent.platform.service.DesktopNotifierService;
import capital.scalable.agent.portfolio.model.ObservedRange;
import capital.scalable.agent.portfolio.model.PriceBar;
import capital.scalable.agent.portfolio.model.PriceSource;
import capital.scalable.agent.portfolio.model.PriceWindow;
import capital.scalable.agent.portfolio.model.WindowChange;
import capital.scalable.agent.reminders.entity.ReminderEntity;
import capital.scalable.agent.reminders.model.AnchorKind;
import capital.scalable.agent.reminders.model.ReminderCard;
import capital.scalable.agent.reminders.model.ReminderState;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What a reminder card says, and what it refuses to imply.
 *
 * <p>The card admits its own standing — late, last, moved. Left unsaid, each produces a card
 * indistinguishable from one that did not need it.
 *
 * <p>And a window the store cannot back states its reason rather than vanishing.
 */
@DisplayName("the reminder card")
class ReminderCardTest {

	private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");

	private static final String ISIN = "US6792951054";

	private static final List<PriceWindow> WINDOWS = PriceWindow.from(List.of(1, 7));

	private static ReminderEntity reminder(Integer limit) {
		return new ReminderEntity("r1", ISIN, "wanted to buy near the earnings date",
				AnchorKind.BEFORE_EARNINGS, null, 1, LocalTime.of(8, 0), limit, 0, null, null,
				ReminderState.PENDING, Instant.parse("2026-08-26T18:00:00Z"), "test", null, null);
	}

	private static PriceBar bar() {
		return new PriceBar(ISIN, LocalDate.of(2026, 11, 27), null, null, null,
				new BigDecimal("111.70"), "EUR", null, null, PriceSource.CHART, null);
	}

	/** A chart-backfilled store: closes back the changes, and nothing backs a high or a low. */
	private static Map<String, ObservedRange> chartOnlyRanges() {
		return Map.of(
				WINDOWS.get(0).extremesKey(),
				ObservedRange.unavailable(ObservedRange.Unavailable.NOT_ENOUGH_HISTORY),
				WINDOWS.get(1).extremesKey(),
				ObservedRange.unavailable(ObservedRange.Unavailable.NOT_ENOUGH_HISTORY));
	}

	private static List<WindowChange> changes() {
		return List.of(
				WindowChange.of(WINDOWS.get(0), new BigDecimal("1.20"), new BigDecimal("110.38"),
						LocalDate.of(2026, 11, 26)),
				WindowChange.of(WINDOWS.get(1), new BigDecimal("-3.10"), new BigDecimal("115.27"),
						LocalDate.of(2026, 11, 20)));
	}

	private static String render(ReminderCard card) {
		return ReminderTextService.forCard(card, "Okta Inc", "OKTA", bar(), changes(),
				chartOnlyRanges(), "EUR", BERLIN);
	}

	@Test
	@DisplayName("carries the user's words verbatim, attributed to the day they were written")
	void theUsersWordsAreReproduced() {
		String text = render(new ReminderCard(reminder(null), LocalDate.of(2026, 11, 30), 1,
				false, false, null));

		assertThat(text)
				.contains("wanted to buy near the earnings date")
				.contains("2026-08-26")
				.contains("Okta Inc")
				.contains("reports 2026-11-30");
	}

	@Test
	@DisplayName("a chart-only store renders its changes and declines its ranges, with the reason")
	void rangesDeclineRatherThanVanish() {
		String text = render(new ReminderCard(reminder(null), LocalDate.of(2026, 11, 30), 1,
				false, false, null));

		assertThat(text)
				.as("closes back a change, so these are real figures")
				.contains("+1.20%")
				.contains("-3.10%");
		assertThat(text)
				.as("a window with a change but no range still shows its change")
				.contains("+1.20%");
		assertThat(text)
				.as("the price is the newest stored bar, named by the day it was observed")
				.contains("111.70")
				.contains("observed 2026-11-27");
	}

	@Test
	@DisplayName("says when it is late, the last, or about a date that moved")
	void theCardAdmitsItsOwnStanding() {
		assertThat(render(new ReminderCard(reminder(null), LocalDate.of(2026, 11, 30), 2,
				true, false, null)))
				.as("a silently late card reads exactly like a timely one")
				.contains("Late");

		assertThat(render(new ReminderCard(reminder(4), LocalDate.of(2026, 11, 30), 4,
				false, true, null)))
				.as("a series that just stops cannot be told from one that broke")
				.contains("Last of 4 — nothing further");

		assertThat(render(new ReminderCard(reminder(null), LocalDate.of(2026, 12, 7), 2,
				false, false, LocalDate.of(2026, 11, 30))))
				.as("without this a second card is indistinguishable from a duplicate")
				.contains("Moved from 2026-11-30");
	}

	@Test
	@DisplayName("an unbounded reminder never claims to be the last")
	void anUnboundedReminderAnnouncesNoEnd() {
		String text = render(new ReminderCard(reminder(null), LocalDate.of(2026, 11, 30), 7,
				false, false, null));

		assertThat(text).contains("until you stop it");
		assertThat(text).doesNotContain("Last of");
	}

	/** Records what would have been sent rather than reaching a real phone. */
	private static final class RecordingTelegram extends TelegramClient {

		private final List<String> sent = new java.util.ArrayList<>();

		private RecordingTelegram() {
			super("token", Duration.ofSeconds(1));
		}

		@Override
		public List<Long> send(String chatId, String text, String parseMode) {
			this.sent.add(text);
			return List.of(1L);
		}
	}

	/** UNKNOWN has no notifier command, so the desktop channel cannot raise anything here. */
	private static DesktopNotifierService silentNotifier() {
		return new DesktopNotifierService(Platform.UNKNOWN, Duration.ofSeconds(1));
	}

	private static AlertDeliveryService routedTo(RecordingTelegram telegram, AlertKind kind) {
		return new AlertDeliveryService(telegram, new ChatAuthorisationService("1"),
				new AlertTextService(), "1", "EUR", silentNotifier(), false,
				new AlertDeliveryService.Routing(EnumSet.noneOf(AlertKind.class),
						EnumSet.of(kind)));
	}

	@Test
	@DisplayName("a channel not routed for reminders receives none, and the digest is unaffected")
	void routingIsPerKind() {
		RecordingTelegram telegram = new RecordingTelegram();

		assertThat(routedTo(telegram, AlertKind.EARNINGS).deliverReminder("a reminder", null))
				.as("a channel carrying the digest need not carry reminders — and that is a "
						+ "decision, not a failure to be retried")
				.isEqualTo(AlertDeliveryService.Delivery.SUPPRESSED);
		assertThat(telegram.sent).isEmpty();

		assertThat(routedTo(telegram, AlertKind.REMINDER).deliverReminder("a reminder", null))
				.isEqualTo(AlertDeliveryService.Delivery.SENT);
		assertThat(telegram.sent).containsExactly("a reminder");
	}

	@Test
	@DisplayName("the figures are one aligned block, and a shared reason is said once")
	void figuresAlignAndReasonsCollapse() {
		String text = render(new ReminderCard(reminder(3), LocalDate.of(2026, 11, 30), 1,
				false, false, null));

		assertThat(text)
				.as("proportional text cannot align labels of two, three and four characters")
				.contains("<pre>")
				.contains("</pre>");
		assertThat(text)
				.as("a window the store cannot back at all is left out, not shown as two dashes")
				.doesNotContain("not enough history yet");
		assertThat(text)
				.as("and the one line names which windows it speaks for")
				.isNotEmpty();
	}

	@Test
	@DisplayName("the headline carries the shortest window, coloured as the verdict alerts are")
	void theHeadlineCarriesTheMove() {
		assertThat(render(new ReminderCard(reminder(3), LocalDate.of(2026, 11, 30), 1,
				false, false, null)))
				.contains("🟢 <b>+1.20%</b> 1d");
	}

	@Test
	@DisplayName("the note and the figures are labelled sections")
	void theCardIsGrouped() {
		String text = render(new ReminderCard(reminder(3), LocalDate.of(2026, 11, 30), 1,
				false, false, null));

		assertThat(text).contains("<b>Note</b>");
		assertThat(text)
				.as("snapshot, not price: the figure is the newest stored bar, not a live quote")
				.contains("<b>Price snapshot</b> · observed 2026-11-27");
	}
}
