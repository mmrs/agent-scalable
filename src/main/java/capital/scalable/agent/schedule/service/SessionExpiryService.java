package capital.scalable.agent.schedule.service;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Objects;

import capital.scalable.agent.broker.entity.SessionSightingEntity;

/**
 * Decides what to say about the broker session's end. Pure: no I/O and no clock of its own.
 *
 * <p>The end is an estimate, the first sighting of a sign-in plus the configured lifetime,
 * because `sc` writes the refresh token's lifetime nowhere. The ended notice is not an estimate:
 * it follows the session file holding no session after one was seen.
 *
 * <p>It never starts a sign-in. Both messages invite the user to send {@code /login} or run the
 * command themselves (rule 2).
 */
public class SessionExpiryService {

	/** The command a message offers, as text for the user to run. */
	static final String SIGN_IN_COMMAND = "sc login --local-read-only";

	private static final DateTimeFormatter WHEN =
			DateTimeFormatter.ofPattern("EEE dd.MM HH:mm", Locale.ENGLISH);

	/**
	 * What one observation leads to.
	 *
	 * @param save the sighting to store, or null when nothing changed
	 * @param message Telegram HTML to send, or null when there is nothing to say
	 */
	public record Outcome(SessionSightingEntity save, String message) {

		static final Outcome NOTHING = new Outcome(null, null);
	}

	private final Duration lifetime;

	private final Duration remindBefore;

	private final ZoneId zone;

	/** The sign-in this process last saw, so a start-up with no session stays quiet. */
	private String seen;

	private boolean endedTold;

	public SessionExpiryService(Duration lifetime, Duration remindBefore, ZoneId zone) {
		this.lifetime = lifetime;
		this.remindBefore = remindBefore;
		this.zone = zone;
	}

	/** When a sign-in is expected to end. */
	public Instant expectedEnd(SessionSightingEntity sighting) {
		return sighting.firstSeenAt().plus(this.lifetime);
	}

	/**
	 * @param fingerprint the current sign-in, empty when the file holds no session
	 * @param stored what is recorded for that sign-in, or null when it is new
	 * @param now the current instant
	 */
	public Outcome observe(String fingerprint, SessionSightingEntity stored, Instant now) {
		if (Objects.isNull(fingerprint) || fingerprint.isEmpty()) {
			if (Objects.nonNull(this.seen) && !this.endedTold) {
				this.endedTold = true;
				return new Outcome(null, endedMessage());
			}
			return Outcome.NOTHING;
		}
		this.seen = fingerprint;
		this.endedTold = false;

		SessionSightingEntity sighting = Objects.nonNull(stored) ? stored
				: new SessionSightingEntity(fingerprint, now, null);
		boolean isNew = Objects.isNull(stored);
		Instant end = expectedEnd(sighting);
		if (Objects.isNull(sighting.remindedAt()) && !now.isBefore(end.minus(this.remindBefore))) {
			return new Outcome(sighting.reminded(now), reminderMessage(end));
		}
		return isNew ? new Outcome(sighting, null) : Outcome.NOTHING;
	}

	String reminderMessage(Instant end) {
		return "⏳ Scalable session ends around <b>" + WHEN.format(end.atZone(this.zone))
				+ "</b> (estimated: " + this.lifetime.toDays() + " days after sign-in).\n"
				+ "Reply /login to sign in again, or run <code>" + SIGN_IN_COMMAND + "</code>.";
	}

	static String endedMessage() {
		return "🔒 Scalable session ended. Monitoring is paused until you sign in again: "
				+ "reply /login, or run <code>" + SIGN_IN_COMMAND + "</code>.";
	}

	/** When a sign-in made at {@code signedInAt} is expected to need renewing, in local time. */
	public String nextDue(Instant signedInAt) {
		return WHEN.format(signedInAt.plus(this.lifetime).atZone(this.zone));
	}
}
