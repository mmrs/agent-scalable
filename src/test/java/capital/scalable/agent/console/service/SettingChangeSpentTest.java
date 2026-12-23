package capital.scalable.agent.console.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.config.ConsoleProperties;
import capital.scalable.agent.config.service.SettingsService;
import capital.scalable.agent.console.entity.SettingChangeEntity;
import capital.scalable.agent.console.repository.SettingChangeRepository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("a settings code acts once: the change is claimed in the database before it is applied")
class SettingChangeSpentTest {

	@Test
	@DisplayName("only the confirm that removed the change applies it, so a second never does")
	void codeActsOnce() {
		Instant now = Instant.parse("2026-11-21T10:00:00Z");
		SettingsService settings = mock(SettingsService.class);
		when(settings.save(anyString(), any(), anyString()))
				.thenReturn(new SettingsService.Saved(Optional.empty(), false, Optional.empty()));
		SettingChangeRepository changes = mock(SettingChangeRepository.class);
		when(changes.findById("owner")).thenReturn(Optional.of(new SettingChangeEntity("owner",
				"agent.watch.enabled", true, "00", LoginCodeService.hash("00", "123456"),
				now.plusSeconds(300), 0)));
		when(changes.deleteByUsernameAndHash("owner", LoginCodeService.hash("00", "123456")))
				.thenReturn(1L, 0L);
		ConsoleProperties.Login limits = new ConsoleProperties.Login("owner@example.com",
				Duration.ofMinutes(5), 5, 5, 100, Duration.ofMinutes(10), Duration.ofDays(14),
				Duration.ofSeconds(10), Duration.ofMinutes(1), 10_000, 20, 10_000);
		Clock clock = Clock.fixed(now, ZoneOffset.UTC);
		SettingChangeService service = new SettingChangeService(settings, changes,
				mock(LoginCodeDeliveryService.class), limits, new LoginRateLimitService(limits, clock),
				clock);

		assertThat(service.confirm("owner", "123456")).isPresent();
		assertThat(service.confirm("owner", "123456")).isEmpty();
		assertThat(service.justApplied("owner")).isPresent();
		service.cancel("owner");
		assertThat(service.justApplied("owner")).as("a later change's code is not answered with this one").isEmpty();
		verify(settings, times(1)).save(anyString(), any(), anyString());
	}

	@Test
	@DisplayName("a claim that fails may have landed, so it is reported as a spent code, not a live one")
	void failedClaimIsASpentCode() {
		Instant now = Instant.parse("2026-11-21T10:00:00Z");
		SettingsService settings = mock(SettingsService.class);
		SettingChangeRepository changes = mock(SettingChangeRepository.class);
		when(changes.findById("owner")).thenReturn(Optional.of(new SettingChangeEntity("owner",
				"agent.watch.enabled", true, "00", LoginCodeService.hash("00", "123456"),
				now.plusSeconds(300), 0)));
		when(changes.deleteByUsernameAndHash(anyString(), anyString()))
				.thenThrow(new IllegalStateException("acknowledgement lost"));
		ConsoleProperties.Login limits = new ConsoleProperties.Login("owner@example.com",
				Duration.ofMinutes(5), 5, 5, 100, Duration.ofMinutes(10), Duration.ofDays(14),
				Duration.ofSeconds(10), Duration.ofMinutes(1), 10_000, 20, 10_000);
		Clock clock = Clock.fixed(now, ZoneOffset.UTC);
		SettingChangeService service = new SettingChangeService(settings, changes,
				mock(LoginCodeDeliveryService.class), limits, new LoginRateLimitService(limits, clock),
				clock);

		assertThatThrownBy(() -> service.confirm("owner", "123456"))
				.isInstanceOf(SettingChangeService.CodeSpentException.class);
		verify(settings, never()).save(anyString(), any(), anyString());
	}

	@Test
	@DisplayName("once the hour's wrong guesses are spent the code dies unread, so not even a right one applies")
	void spentGuessesEndTheCodeBeforeItIsCompared() {
		Instant now = Instant.parse("2026-11-21T10:00:00Z");
		SettingsService settings = mock(SettingsService.class);
		SettingChangeRepository changes = mock(SettingChangeRepository.class);
		when(changes.findById("owner")).thenReturn(Optional.of(new SettingChangeEntity("owner",
				"agent.watch.enabled", true, "00", LoginCodeService.hash("00", "123456"),
				now.plusSeconds(300), 0)));
		ConsoleProperties.Login limits = new ConsoleProperties.Login("owner@example.com",
				Duration.ofMinutes(5), 1, 1, 100, Duration.ofMinutes(10), Duration.ofDays(14),
				Duration.ofSeconds(10), Duration.ofMinutes(1), 10_000, 20, 10_000);
		Clock clock = Clock.fixed(now, ZoneOffset.UTC);
		LoginRateLimitService limiter = new LoginRateLimitService(limits, clock);
		limiter.trySettingsMiss("owner");
		SettingChangeService service = new SettingChangeService(settings, changes,
				mock(LoginCodeDeliveryService.class), limits, limiter, clock);

		assertThatThrownBy(() -> service.confirm("owner", "123456"))
				.isInstanceOf(SettingsService.RefusedChangeException.class)
				.hasMessageContaining("Too many wrong codes");
		verify(settings, never()).save(anyString(), any(), anyString());
		verify(changes).deleteById("owner");
	}
}
