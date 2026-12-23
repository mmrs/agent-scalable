package capital.scalable.agent.ingest.service;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.scheduling.TriggerContext;
import org.springframework.scheduling.support.SimpleTriggerContext;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("a live cadence is read again before every firing, and a switched-off one comes back")
class LiveCronTriggerTest {

	private static final ZoneId UTC = ZoneOffset.UTC;

	private static TriggerContext at(String instant) {
		return new SimpleTriggerContext(Clock.fixed(Instant.parse(instant), UTC));
	}

	@Test
	@DisplayName("a cadence changed between firings applies from the next one, no restart")
	void changeAppliesFromTheNextFiring() {
		AtomicReference<String> cron = new AtomicReference<>("0 * * * * *");
		LiveCronTrigger trigger = new LiveCronTrigger("agent.ingest.snapshot.cron", cron::get, UTC);

		assertThat(trigger.nextExecution(at("2026-12-19T10:00:00Z")))
				.isEqualTo(Instant.parse("2026-12-19T10:01:00Z"));

		cron.set("0 */5 * * * *");

		assertThat(trigger.nextExecution(at("2026-12-19T10:00:30Z")))
				.isEqualTo(Instant.parse("2026-12-19T10:05:00Z"));
	}

	@Test
	@DisplayName("\"-\" never fires, is looked at again a minute later, and switching back resumes")
	void switchedOffComesBack() {
		AtomicReference<String> cron = new AtomicReference<>("-");
		LiveCronTrigger trigger = new LiveCronTrigger("agent.ingest.transactions.cron", cron::get, UTC);

		assertThat(trigger.enabled()).isFalse();
		assertThat(trigger.nextExecution(at("2026-12-19T10:00:00Z")))
				.isEqualTo(Instant.parse("2026-12-19T10:01:00Z"));

		cron.set("0 */10 * * * *");

		assertThat(trigger.enabled()).isTrue();
		assertThat(trigger.nextExecution(at("2026-12-19T10:01:00Z")))
				.isEqualTo(Instant.parse("2026-12-19T10:10:00Z"));
	}

	@Test
	@DisplayName("a cron that does not parse is treated as off, never as a crash")
	void garbageIsOff() {
		LiveCronTrigger trigger = new LiveCronTrigger("agent.ingest.session.cron", () -> "not a cron", UTC);

		assertThat(trigger.enabled()).isFalse();
		assertThat(trigger.nextExecution(at("2026-12-19T10:00:00Z")))
				.isEqualTo(Instant.parse("2026-12-19T10:01:00Z"));
	}

	@Test
	@DisplayName("the zone decides which wall clock the cron reads, so daylight saving is followed")
	void readsInTheConfiguredZone() {
		LiveCronTrigger trigger = new LiveCronTrigger("agent.ingest.snapshot.cron", () -> "0 0 23 * * *",
				ZoneId.of("Europe/Berlin"));

		assertThat(trigger.nextExecution(at("2026-12-19T10:00:00Z")))
				.isEqualTo(Instant.parse("2026-12-19T22:00:00Z"));
		assertThat(trigger.nextExecution(at("2026-07-19T10:00:00Z")))
				.isEqualTo(Instant.parse("2026-07-19T21:00:00Z"));
	}

	@Test
	@DisplayName("a cron that parses and never comes, like 30 February, is looked at again rather than ending the job")
	void neverComingIsLookedAtAgain() {
		LiveCronTrigger trigger = new LiveCronTrigger("agent.ingest.session.cron", () -> "0 0 0 30 2 *", UTC);

		assertThat(trigger.nextExecution(at("2026-12-19T10:00:00Z")))
				.isEqualTo(Instant.parse("2026-12-19T10:01:00Z"));
	}
}
