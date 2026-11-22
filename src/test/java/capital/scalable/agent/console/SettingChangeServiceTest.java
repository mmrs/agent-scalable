package capital.scalable.agent.console;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.config.ConsoleProperties;
import capital.scalable.agent.config.service.SettingsService;
import capital.scalable.agent.config.service.SettingsService.RefusedChangeException;
import capital.scalable.agent.console.repository.SettingChangeRepository;
import capital.scalable.agent.console.service.LoginCodeDeliveryService;
import capital.scalable.agent.console.service.LoginRateLimitService;
import capital.scalable.agent.console.service.SettingChangeService;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@DisplayName("the settings code is held to the hourly cap")
class SettingChangeServiceTest {

	@Test
	@DisplayName("past settings-codes-per-hour no code is sent, whatever the sign-in cap, so misses cannot be traded for fresh codes")
	void codesAreCapped() {
		SettingsService settings = mock(SettingsService.class);
		when(settings.prepare(anyString(), anyString())).thenReturn(true);
		LoginCodeDeliveryService delivery = mock(LoginCodeDeliveryService.class);
		when(delivery.sendTelegram(anyString())).thenReturn(true);
		ConsoleProperties.Login limits = new ConsoleProperties.Login("owner@example.com",
				Duration.ofMinutes(5), 5, 100, 100, Duration.ofMinutes(10), Duration.ofDays(14),
				Duration.ofSeconds(10), Duration.ofMinutes(1), 10_000, 2, 10_000);
		Clock clock = Clock.fixed(Instant.parse("2026-11-21T10:00:00Z"), ZoneOffset.UTC);
		SettingChangeService service = new SettingChangeService(settings,
				mock(SettingChangeRepository.class), delivery, limits,
				new LoginRateLimitService(limits, clock), clock);

		assertThatCode(() -> service.propose("owner", "agent.watch.enabled", "true")).doesNotThrowAnyException();
		assertThatCode(() -> service.propose("owner", "agent.watch.enabled", "true")).doesNotThrowAnyException();
		assertThatThrownBy(() -> service.propose("owner", "agent.watch.enabled", "true"))
				.isInstanceOf(RefusedChangeException.class).hasMessageContaining("Too many codes");
	}
}
