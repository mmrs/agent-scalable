package capital.scalable.agent.chat.service;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import capital.scalable.agent.config.entity.InstrumentEntity;
import capital.scalable.agent.config.repository.InstrumentRepository;
import capital.scalable.agent.portfolio.model.ObservedRange;
import capital.scalable.agent.portfolio.model.PriceBar;
import capital.scalable.agent.portfolio.model.WindowChange;
import capital.scalable.agent.portfolio.repository.PriceHistoryRepository;
import capital.scalable.agent.portfolio.service.PriceWindowService;
import capital.scalable.agent.reminders.model.AnchorKind;
import capital.scalable.agent.reminders.model.ReminderCard;
import capital.scalable.agent.reminders.service.ReminderDelivery;
import capital.scalable.agent.reminders.service.ReminderDelivery.Outcome;

import lombok.extern.slf4j.Slf4j;

import org.springframework.stereotype.Service;

/**
 * Puts a reminder on the user's phone, with the instrument's figures beside it.
 *
 * <p>The figures cost one database read and no broker call, which is the same bargain the brief
 * makes: the price is the newest stored bar rather than a fresh quote, and the card says which day
 * it was observed on instead of implying it is live.
 *
 * <p>A reminder with no stored price still goes out. The text is the point; the figures are
 * context, and withholding the whole card because a window cannot be backed would be the tail
 * wagging the dog.
 */
@Slf4j
@Service
public class ReminderDeliveryService implements ReminderDelivery {

	private final AlertDeliveryService alerts;

	private final InstrumentRepository instruments;

	private final PriceHistoryRepository history;

	private final PriceWindowService windows;

	private final ZoneId localZone;

	private final Clock clock;

	public ReminderDeliveryService(AlertDeliveryService alerts, InstrumentRepository instruments,
			PriceHistoryRepository history, PriceWindowService windows, ZoneId localZone,
			Clock clock) {
		this.alerts = alerts;
		this.instruments = instruments;
		this.history = history;
		this.windows = windows;
		this.localZone = localZone;
		this.clock = clock;
	}

	@Override
	public Outcome deliver(ReminderCard card) {
		LocalDate today = LocalDate.ofInstant(this.clock.instant(), this.localZone);
		Optional<InstrumentEntity> instrument = Objects.isNull(card.reminder().isin())
				? Optional.empty()
				: this.instruments.find(card.reminder().isin());
		PriceBar latest = latestBar(card, today);

		List<WindowChange> changes = List.of();
		Map<String, ObservedRange> ranges = Map.of();
		if (Objects.nonNull(latest) && Objects.nonNull(latest.close())) {
			// As of the bar's own day, not today: with an older bar the 1d baseline resolves to
			// that same bar and the card reports +0.00%.
			//
			// A wrong figure rather than an absent one, on any weekend or pre-capture delivery.
			PriceWindowService.PriceView view = this.windows.viewFor(
					Map.of(card.reminder().isin(), latest.close()), latest.date());
			changes = view.changesFor(card.reminder().isin());
			ranges = view.extremesFor(card.reminder().isin());
		}

		String text = ReminderTextService.forCard(card,
				instrument.map(InstrumentEntity::name).orElse(null),
				instrument.map(InstrumentEntity::financeSymbol).orElse(null),
				latest, changes, ranges,
				Objects.isNull(latest) ? "" : latest.currency(), this.localZone);

		return switch (this.alerts.deliverReminder(text, banner(card, instrument, latest))) {
			case SENT -> Outcome.DELIVERED;
			case SUPPRESSED -> {
				log.debug("Reminder {} is not carried by any routed channel.",
						card.reminder().id());
				yield Outcome.SUPPRESSED;
			}
			case FAILED -> {
				log.warn("Reminder {} could not be sent; leaving it owed.", card.reminder().id());
				yield Outcome.FAILED;
			}
		};
	}

	/**
	 * The desktop form, so putting {@code REMINDER} in {@code desktop-kinds} actually does
	 * something. Passing null here left that branch unreachable.
	 */
	private static LocalAlertTextService.Banner banner(ReminderCard card,
			Optional<InstrumentEntity> instrument, PriceBar latest) {
		String who = instrument.map(InstrumentEntity::name).orElse("A reminder");
		// Only an earnings anchor reports. A named date has no report, as the Telegram headline
		// already knows — this said "reports" for both.
		String what = card.reminder().anchor() == AnchorKind.AT
				? who + " · " + card.event()
				: who + " reports " + card.event();
		if (card.wasMoved()) {
			what += " (moved from " + card.movedFrom() + ")";
		}

		StringBuilder body = new StringBuilder();
		if (card.late()) {
			body.append("Late — owed earlier.\n");
		}
		body.append(card.reminder().text());
		if (Objects.nonNull(latest) && Objects.nonNull(latest.close())) {
			body.append('\n').append(latest.currency()).append(' ').append(latest.close())
					.append(" observed ").append(latest.date());
		}
		// The same two admissions the Telegram card makes. A banner is a delivery, so a late or
		// final one that does not say so is as misleading here as it would be there.
		if (card.finalDelivery() && card.reminder().limit() > 1) {
			body.append("\nThe last of ").append(card.reminder().limit()).append('.');
		}
		return new LocalAlertTextService.Banner(what, body.toString(),
				"reminder." + card.reminder().id(), Objects.toString(card.reminder().isin(), ""));
	}

	private PriceBar latestBar(ReminderCard card, LocalDate today) {
		if (Objects.isNull(card.reminder().isin())) {
			return null;
		}
		return this.history.latestOnOrBefore(card.reminder().isin(), today).orElse(null);
	}
}
