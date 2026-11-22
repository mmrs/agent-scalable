package capital.scalable.agent.console;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import capital.scalable.agent.config.ConsoleProperties;
import capital.scalable.agent.console.service.LoginRateLimitService;

import static org.assertj.core.api.Assertions.assertThat;

/** Who counts as one client, and what happens past the limit. */
class LoginRateLimitFilterTest {

	@Test
	@DisplayName("a forwarded address from a remote peer is ignored")
	void remotePeerCannotForward() {
		MockHttpServletRequest request = post("203.0.113.9");
		request.addHeader("X-Forwarded-For", "198.51.100.1");

		assertThat(LoginRateLimitFilter.client(request)).isEqualTo("203.0.113.9");
	}

	@Test
	@DisplayName("behind the local proxy, the hop it appended counts, not what the caller sent")
	void proxyHopCounts() {
		MockHttpServletRequest request = post("127.0.0.1");
		request.addHeader("X-Forwarded-For", "10.9.9.9, 1.2.3.4, 198.51.100.7");

		assertThat(LoginRateLimitFilter.client(request)).isEqualTo("198.51.100.7");
	}

	@Test
	@DisplayName("past the limit a client is turned away before a code is issued or checked")
	void limitTurnsAway() throws Exception {
		ConsoleProperties.Login login = new ConsoleProperties.Login("owner@example.com",
				Duration.ofMinutes(5), 5, 5, 2, Duration.ofMinutes(10), Duration.ofDays(14),
				Duration.ofSeconds(30), Duration.ofMinutes(1), 10_000, 20, 10_000);
		LoginRateLimitFilter filter = new LoginRateLimitFilter(new LoginRateLimitService(login,
				Clock.fixed(Instant.parse("2026-11-20T10:00:00Z"), ZoneOffset.UTC)));

		for (int request = 0; request < 2; request++) {
			MockFilterChain chain = new MockFilterChain();
			filter.doFilter(post("198.51.100.7"), new MockHttpServletResponse(), chain);
			assertThat(chain.getRequest()).isNotNull();
		}
		MockFilterChain chain = new MockFilterChain();
		MockHttpServletResponse response = new MockHttpServletResponse();
		filter.doFilter(post("198.51.100.7"), response, chain);

		assertThat(chain.getRequest()).as("the chain must not run past the limit").isNull();
		assertThat(response.getRedirectedUrl()).isEqualTo("/console/login?wait");
	}

	private static MockHttpServletRequest post(String peer) {
		MockHttpServletRequest request = new MockHttpServletRequest("POST", "/console/login/send");
		request.setRemoteAddr(peer);
		return request;
	}

	@Test
	@DisplayName("only the configured address is counted, so its hour is its own")
	void onlyTheOwnerIsCounted() {
		ConsoleProperties.Login login = new ConsoleProperties.Login("owner@example.com",
				Duration.ofMinutes(5), 5, 2, 100, Duration.ofMinutes(10), Duration.ofDays(14),
				Duration.ofSeconds(30), Duration.ofMinutes(1), 1, 20, 10_000);
		LoginRateLimitService limits = new LoginRateLimitService(login,
				Clock.fixed(Instant.parse("2026-11-20T10:00:00Z"), ZoneOffset.UTC));

		assertThat(limits.tryIssue()).isTrue();
		assertThat(limits.tryIssue()).isTrue();
		assertThat(limits.tryIssue()).isFalse();
	}

	@Test
	@DisplayName("the spent notice is claimed once at a time, and once delivered not again for the hour")
	void spentNoticeIsClaimedOnceAnHour() {
		ConsoleProperties.Login login = new ConsoleProperties.Login("owner@example.com",
				Duration.ofMinutes(5), 5, 1, 100, Duration.ofMinutes(10), Duration.ofDays(14),
				Duration.ofSeconds(30), Duration.ofMinutes(1), 1, 20, 10_000);
		AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-11-20T10:00:00Z"));
		LoginRateLimitService limits = new LoginRateLimitService(login, new Clock() {
			@Override
			public ZoneId getZone() {
				return ZoneOffset.UTC;
			}

			@Override
			public Clock withZone(ZoneId zone) {
				return this;
			}

			@Override
			public Instant instant() {
				return now.get();
			}
		});

		assertThat(limits.claimSpentNotice()).isTrue();
		assertThat(limits.claimSpentNotice()).as("one attempt in flight").isFalse();
		limits.spentSent(false);
		assertThat(limits.claimSpentNotice()).as("a failed notice is tried again").isTrue();
		limits.spentSent(true);
		now.set(Instant.parse("2026-11-20T10:59:00Z"));
		assertThat(limits.claimSpentNotice()).as("told within the hour").isFalse();
		now.set(Instant.parse("2026-11-20T11:01:00Z"));
		assertThat(limits.claimSpentNotice()).isTrue();
	}

	@Test
	@DisplayName("a spent hour is written to Activity once an hour, however many refusals retry the notice")
	void spentIsRecordedOnceAnHour() {
		ConsoleProperties.Login login = new ConsoleProperties.Login("owner@example.com",
				Duration.ofMinutes(5), 5, 1, 100, Duration.ofMinutes(10), Duration.ofDays(14),
				Duration.ofSeconds(30), Duration.ofMinutes(1), 1, 20, 10_000);
		LoginRateLimitService limits = new LoginRateLimitService(login,
				Clock.fixed(Instant.parse("2026-11-20T10:00:00Z"), ZoneOffset.UTC));

		assertThat(limits.recordSpent()).isTrue();
		assertThat(limits.recordSpent()).isFalse();
	}

	@Test
	@DisplayName("settings guesses stay at attempts-per-code × codes-per-hour, however many settings codes are allowed")
	void settingsGuessesKeepTheOldBudget() {
		ConsoleProperties.Login login = new ConsoleProperties.Login("owner@example.com",
				Duration.ofMinutes(5), 2, 2, 100, Duration.ofMinutes(10), Duration.ofDays(14),
				Duration.ofSeconds(30), Duration.ofMinutes(1), 10, 50, 10_000);
		LoginRateLimitService limits = new LoginRateLimitService(login,
				Clock.fixed(Instant.parse("2026-11-20T10:00:00Z"), ZoneOffset.UTC));

		for (int i = 0; i < 4; i++) {
			assertThat(limits.trySettingsMiss("owner")).isTrue();
		}
		assertThat(limits.trySettingsMiss("owner")).as("2 attempts × 2 codes an hour").isFalse();
		assertThat(limits.settingsMissesLeft("owner")).isFalse();
		assertThat(limits.settingsMissesLeft("other")).isTrue();
	}

	@Test
	@DisplayName("sign-in codes stop at codes-per-day however many hours pass, so guessing is bounded over days")
	void codesStopAtTheDailyCap() {
		ConsoleProperties.Login login = new ConsoleProperties.Login("owner@example.com",
				Duration.ofMinutes(5), 5, 5, 100, Duration.ofMinutes(10), Duration.ofDays(14),
				Duration.ofSeconds(30), Duration.ofMinutes(1), 10, 20, 3);
		AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-11-20T10:00:00Z"));
		LoginRateLimitService limits = new LoginRateLimitService(login, new Clock() {
			@Override
			public ZoneId getZone() {
				return ZoneOffset.UTC;
			}

			@Override
			public Clock withZone(ZoneId zone) {
				return this;
			}

			@Override
			public Instant instant() {
				return now.get();
			}
		});

		for (int hour = 0; hour < 3; hour++) {
			now.set(Instant.parse("2026-11-20T10:00:00Z").plus(Duration.ofHours(hour * 2L)));
			assertThat(limits.tryIssue()).isTrue();
		}
		now.set(Instant.parse("2026-11-20T20:00:00Z"));
		assertThat(limits.tryIssue()).as("a fresh hour, but the day's codes are spent").isFalse();
		now.set(Instant.parse("2026-11-21T10:30:00Z"));
		assertThat(limits.tryIssue()).as("a day later").isTrue();
	}
}
