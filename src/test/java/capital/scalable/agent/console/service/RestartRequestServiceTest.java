package capital.scalable.agent.console.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.activity.entity.ActivityEventEntity.Kind;
import capital.scalable.agent.activity.service.ActivityService;
import capital.scalable.agent.config.ConsoleProperties;
import capital.scalable.agent.console.service.TelegramCodeHold.RefusedException;
import capital.scalable.agent.platform.service.ServiceRestartService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("a console restart waits for its Telegram code, and one code restarts once")
class RestartRequestServiceTest {

	private static final Instant NOW = Instant.parse("2026-11-22T10:00:00Z");

	private static final ConsoleProperties.Login LIMITS = new ConsoleProperties.Login("owner@example.com",
			Duration.ofMinutes(5), 3, 5, 100, Duration.ofMinutes(10), Duration.ofDays(14),
			Duration.ofSeconds(10), Duration.ofMinutes(1), 10_000, 20, 10_000);

	private final ServiceRestartService restarter = mock(ServiceRestartService.class);

	private final LoginCodeDeliveryService delivery = mock(LoginCodeDeliveryService.class);

	private final ActivityService activity = mock(ActivityService.class);

	private final AtomicReference<String> sent = new AtomicReference<>();

	private RestartRequestService service(Clock clock) {
		when(this.restarter.unit()).thenReturn(Optional.of("agent-scalable.service"));
		when(this.delivery.sendTelegram(anyString())).thenAnswer(call -> {
			this.sent.set(call.getArgument(0));
			return true;
		});
		return new RestartRequestService(this.restarter, new TelegramCodeHold(this.delivery, LIMITS,
				new LoginRateLimitService(LIMITS, clock), clock, "Nothing was restarted."), this.activity);
	}

	private String code() {
		return this.sent.get().lines().filter(line -> line.startsWith("Code: ")).findFirst().orElseThrow()
				.substring("Code: ".length());
	}

	@Test
	@DisplayName("the right code restarts once and is recorded; the same code again does nothing")
	void codeRestartsOnce() {
		RestartRequestService service = service(Clock.fixed(NOW, ZoneOffset.UTC));
		when(this.restarter.restart()).thenReturn(true);
		service.propose("owner");

		assertThat(service.confirm("owner", code())).isTrue();
		assertThat(service.confirm("owner", code())).isFalse();
		verify(this.restarter, times(1)).restart();
		verify(this.activity).record(any(Kind.class), anyString(), anyString());
	}

	@Test
	@DisplayName("a wrong code restarts nothing, and the last allowed miss ends the request")
	void wrongCodes() {
		RestartRequestService service = service(Clock.fixed(NOW, ZoneOffset.UTC));
		service.propose("owner");
		String right = code();
		String wrong = right.equals("000000") ? "111111" : "000000";

		assertThat(service.confirm("owner", wrong)).isFalse();
		assertThat(service.confirm("owner", wrong)).isFalse();
		assertThat(service.confirm("owner", wrong)).isFalse();
		assertThat(service.pending("owner")).isEmpty();
		assertThat(service.confirm("owner", right)).isFalse();
		verify(this.restarter, never()).restart();
	}

	@Test
	@DisplayName("a code past its time restarts nothing")
	void lateCode() {
		AtomicReference<Instant> now = new AtomicReference<>(NOW);
		Clock clock = new Clock() {
			@Override public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
			@Override public Clock withZone(java.time.ZoneId zone) { return this; }
			@Override public Instant instant() { return now.get(); }
		};
		RestartRequestService service = service(clock);
		service.propose("owner");
		now.set(NOW.plus(Duration.ofMinutes(6)));

		assertThat(service.confirm("owner", code())).isFalse();
		verify(this.restarter, never()).restart();
	}

	@Test
	@DisplayName("with no unit to restart, no code is sent")
	void noUnitNoCode() {
		RestartRequestService service = service(Clock.fixed(NOW, ZoneOffset.UTC));
		when(this.restarter.unit()).thenReturn(Optional.empty());

		assertThatThrownBy(() -> service.propose("owner")).isInstanceOf(RefusedException.class);
		verify(this.delivery, never()).sendTelegram(anyString());
	}

	@Test
	@DisplayName("a code Telegram did not take leaves nothing waiting")
	void undeliveredCode() {
		RestartRequestService service = service(Clock.fixed(NOW, ZoneOffset.UTC));
		when(this.delivery.sendTelegram(anyString())).thenReturn(false);

		assertThatThrownBy(() -> service.propose("owner")).isInstanceOf(RefusedException.class);
		assertThat(service.pending("owner")).isEmpty();
	}

	@Test
	@DisplayName("systemd refusing is said, not shown as a restart, and the history records the refusal")
	void systemdRefuses() {
		RestartRequestService service = service(Clock.fixed(NOW, ZoneOffset.UTC));
		when(this.restarter.restart()).thenReturn(false);
		service.propose("owner");

		assertThatThrownBy(() -> service.confirm("owner", code())).isInstanceOf(RefusedException.class);
		verify(this.activity).record(Kind.RESTARTED, "The console's restart was refused by systemd", "agent");
	}
}
