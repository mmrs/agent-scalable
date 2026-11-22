package capital.scalable.agent.schedule.service;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.broker.entity.SessionSightingEntity;

import static org.assertj.core.api.Assertions.assertThat;

/** Every scenario in the session-expiry spec, against the pure decision. */
class SessionExpiryServiceTest {

	private static final Instant SIGNED_IN = Instant.parse("2026-10-10T10:05:00Z");

	private static final Duration WEEK = Duration.ofDays(7);

	private static final Duration DAY = Duration.ofHours(24);

	private final SessionExpiryService expiry =
			new SessionExpiryService(WEEK, DAY, ZoneId.of("Europe/Berlin"));

	@Test
	@DisplayName("a new sign-in is recorded at the instant it is first seen, and says nothing")
	void newSignInIsRecorded() {
		SessionExpiryService.Outcome outcome = this.expiry.observe("fp-1", null, SIGNED_IN);

		assertThat(outcome.save()).isEqualTo(new SessionSightingEntity("fp-1", SIGNED_IN, null));
		assertThat(outcome.message()).isNull();
	}

	@Test
	@DisplayName("before the lead time a known sign-in changes nothing")
	void quietBeforeTheLeadTime() {
		SessionSightingEntity stored = new SessionSightingEntity("fp-1", SIGNED_IN, null);

		SessionExpiryService.Outcome outcome =
				this.expiry.observe("fp-1", stored, SIGNED_IN.plus(Duration.ofDays(5)));

		assertThat(outcome.save()).isNull();
		assertThat(outcome.message()).isNull();
	}

	@Test
	@DisplayName("within the lead time it reminds once, naming the estimated end and /login")
	void remindsWithinTheLeadTime() {
		SessionSightingEntity stored = new SessionSightingEntity("fp-1", SIGNED_IN, null);
		Instant now = SIGNED_IN.plus(WEEK).minus(DAY);

		SessionExpiryService.Outcome outcome = this.expiry.observe("fp-1", stored, now);

		assertThat(outcome.save().remindedAt()).isEqualTo(now);
		// 17.10 10:05 UTC is 12:05 in Berlin.
		assertThat(outcome.message())
				.contains("Sat 17.10 12:05", "estimated", "/login", "sc login --local-read-only");
	}

	@Test
	@DisplayName("a changed lead time applies at the next tick, no restart")
	void changedLeadTimeIsLive() {
		SessionSightingEntity stored = new SessionSightingEntity("fp-1", SIGNED_IN, null);
		AtomicReference<Duration> lead = new AtomicReference<>(DAY);
		SessionExpiryService live = new SessionExpiryService(() -> WEEK, lead::get,
				ZoneId.of("Europe/Berlin"));
		Instant twoDaysBefore = SIGNED_IN.plus(WEEK).minus(Duration.ofDays(2));

		assertThat(live.observe("fp-1", stored, twoDaysBefore).message()).isNull();
		lead.set(Duration.ofDays(3));
		assertThat(live.observe("fp-1", stored, twoDaysBefore).message()).contains("/login");
	}

	@Test
	@DisplayName("a sign-in already reminded is never reminded again, across a restart")
	void noRepeat() {
		SessionSightingEntity reminded = new SessionSightingEntity("fp-1", SIGNED_IN,
				SIGNED_IN.plus(Duration.ofDays(6)));
		SessionExpiryService restarted =
				new SessionExpiryService(WEEK, DAY, ZoneId.of("Europe/Berlin"));

		SessionExpiryService.Outcome outcome =
				restarted.observe("fp-1", reminded, SIGNED_IN.plus(Duration.ofHours(160)));

		assertThat(outcome.message()).isNull();
	}

	@Test
	@DisplayName("signing in early starts a new countdown and says nothing about the old one")
	void earlySignInStartsAgain() {
		SessionSightingEntity old = new SessionSightingEntity("fp-1", SIGNED_IN, null);
		this.expiry.observe("fp-1", old, SIGNED_IN.plus(Duration.ofDays(5)));

		Instant now = SIGNED_IN.plus(Duration.ofDays(6).plusHours(1));
		SessionExpiryService.Outcome outcome = this.expiry.observe("fp-2", null, now);

		assertThat(outcome.save()).isEqualTo(new SessionSightingEntity("fp-2", now, null));
		assertThat(outcome.message()).isNull();
	}

	@Test
	@DisplayName("a session that disappears after being seen is reported once")
	void lapseIsReportedOnce() {
		this.expiry.observe("fp-1", new SessionSightingEntity("fp-1", SIGNED_IN, null), SIGNED_IN);

		SessionExpiryService.Outcome first = this.expiry.observe("", null, SIGNED_IN.plus(WEEK));
		SessionExpiryService.Outcome second =
				this.expiry.observe("", null, SIGNED_IN.plus(WEEK).plusSeconds(300));

		assertThat(first.message()).contains("session ended", "/login");
		assertThat(second.message()).isNull();
	}

	@Test
	@DisplayName("no session at start-up says nothing, because nothing was seen to end")
	void quietStartUp() {
		assertThat(this.expiry.observe("", null, SIGNED_IN)).isEqualTo(
				SessionExpiryService.Outcome.NOTHING);
	}

	@Test
	@DisplayName("after a lapse, a new sign-in and a later lapse are reported again")
	void lapseAfterRenewalIsReported() {
		this.expiry.observe("fp-1", new SessionSightingEntity("fp-1", SIGNED_IN, null), SIGNED_IN);
		this.expiry.observe("", null, SIGNED_IN.plus(WEEK));
		this.expiry.observe("fp-2", null, SIGNED_IN.plus(WEEK).plusSeconds(600));

		assertThat(this.expiry.observe("", null, SIGNED_IN.plus(WEEK.multipliedBy(2))).message())
				.contains("session ended");
	}
}
