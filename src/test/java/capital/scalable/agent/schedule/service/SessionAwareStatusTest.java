package capital.scalable.agent.schedule.service;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.schedule.service.BackgroundStatusService.Component;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A deploy with a dead session must not announce that everything is working.
 *
 * <p>It did, on 22.08.2026. The notice read "all services operational" and, two lines below,
 * "SC SESSION NOT LOGGED IN" — while the sync had been failing every ten minutes for half an hour.
 *
 * <p>Nothing was unknown at the time. {@code StartupNoticeService} had already computed the mode
 * and used it for the stamp alone; "operational" meant switched on and wired up, which a monitor
 * with no session is, perfectly, while being unable to do anything at all.
 */
@DisplayName("a broken session is a broken service")
class SessionAwareStatusTest {

	private static Component operational(String name) {
		return new Component(name, true, true, "fine");
	}

	private static Component broken(String name) {
		return new Component(name, true, false, "the broker session is NOT LOGGED IN");
	}

	@ParameterizedTest(name = "{0} can read the account")
	@DisplayName("a session that can read the account is usable")
	@EnumSource(value = SessionMode.class,
			names = { "READ_ONLY", "READ_WRITE", "UNKNOWN" })
	void readableSessionsAreUsable(SessionMode mode) {
		assertThat(mode.usable()).isTrue();
	}

	@ParameterizedTest(name = "{0} cannot")
	@DisplayName("a session that cannot reach the account is not usable")
	@EnumSource(value = SessionMode.class,
			names = { "NOT_LOGGED_IN", "NOT_INSTALLED", "NOT_ALLOWLISTED" })
	void unreachableSessionsAreNotUsable(SessionMode mode) {
		assertThat(mode.usable()).isFalse();
	}

	@Test
	@DisplayName("UNKNOWN stays usable, or the alarm could never clear")
	void unknownIsNotAFault() {
		// This CLI does not report scope, so UNKNOWN is the ordinary healthy answer on every
		// cycle. Treating it as broken would raise a warning that no login could ever silence,
		// which is how an amber badge stops being read at all.
		assertThat(SessionMode.UNKNOWN.usable())
				.as("the normal healthy answer must not read as a fault")
				.isTrue();
	}

	@Test
	@DisplayName("the notice cannot claim all is well while the session is dead")
	void aDeadSessionIsNeverAllOperational() {
		String text = StartupNoticeService.compose(
				List.of(broken("monitor"), operational("earnings"), operational("chat"),
						broken("trade-history")),
				SessionMode.NOT_LOGGED_IN);

		assertThat(text)
				.as("the header is what a phone's notification preview shows")
				.doesNotContain("all services operational")
				.startsWith("🚀 Agent deployed — 2 of 4 services need attention");
		assertThat(text).contains("SC SESSION NOT LOGGED IN");
		assertThat(text).contains("⚠️ monitor").contains("⚠️ trade-history");
	}

	@Test
	@DisplayName("a broken monitor says why, not what it would have done")
	void aBrokenComponentKeepsItsDiagnostic() {
		String text = StartupNoticeService.compose(
				List.of(broken("monitor")), SessionMode.NOT_LOGGED_IN);

		assertThat(text)
				.as("the capability line would claim it is watching holdings")
				.doesNotContain("watching your holdings")
				.contains("the broker session is NOT LOGGED IN");
	}
}
