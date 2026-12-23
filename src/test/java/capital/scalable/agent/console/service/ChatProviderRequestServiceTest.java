package capital.scalable.agent.console.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.activity.entity.ActivityEventEntity.Kind;
import capital.scalable.agent.activity.service.ActivityService;
import capital.scalable.agent.chat.service.ChatProviderSwitchService;
import capital.scalable.agent.chat.service.ChatProviderSwitchService.Outcome;
import capital.scalable.agent.config.ConsoleProperties;
import capital.scalable.agent.console.service.TelegramCodeHold.RefusedException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("a switch of the chat's provider waits for its Telegram code, and does what that code was sent for")
class ChatProviderRequestServiceTest {

	private static final Instant NOW = Instant.parse("2026-11-22T10:00:00Z");

	private static final ConsoleProperties.Login LIMITS = new ConsoleProperties.Login("owner@example.com",
			Duration.ofMinutes(5), 3, 5, 100, Duration.ofMinutes(10), Duration.ofDays(14),
			Duration.ofSeconds(10), Duration.ofMinutes(1), 10_000, 20, 10_000);

	private final ChatProviderSwitchService providers = mock(ChatProviderSwitchService.class);

	private final LoginCodeDeliveryService delivery = mock(LoginCodeDeliveryService.class);

	private final ActivityService activity = mock(ActivityService.class);

	private final List<String> sent = new ArrayList<>();

	private final LoginRateLimitService limiter = mock(LoginRateLimitService.class);

	private final ChatProviderRequestService service = new ChatProviderRequestService(this.providers,
			new TelegramCodeHold(this.delivery, LIMITS, this.limiter, Clock.fixed(NOW, ZoneOffset.UTC),
					"Nothing was changed."), this.activity);

	@BeforeEach
	void ready() {
		when(this.limiter.settingsMissesLeft(any())).thenReturn(true);
		when(this.limiter.trySettingsMiss(any())).thenReturn(true);
		when(this.limiter.tryConfirmation(any())).thenReturn(true);
		when(this.delivery.sendTelegram(anyString())).thenAnswer(call -> this.sent.add(call.getArgument(0)));
		when(this.providers.refusal(any())).thenReturn(Optional.empty());
		when(this.providers.use(any())).thenReturn(new Outcome(true, "Now answering."));
	}

	private String code() {
		return this.sent.getLast().lines().filter(line -> line.startsWith("Code: ")).findFirst().orElseThrow()
				.substring("Code: ".length());
	}

	@Test
	@DisplayName("the right code switches once and is recorded; a wrong one switches nothing")
	void codeSwitchesOnce() {
		this.service.propose("owner", "claude");
		assertThat(this.sent).singleElement().asString().contains("claude");
		String right = code();

		assertThat(this.service.confirm("owner", right.equals("000000") ? "111111" : "000000")).isEmpty();
		verify(this.providers, never()).use(any());
		assertThat(this.service.confirm("owner", right)).contains("Now answering.");
		assertThat(this.service.confirm("owner", right)).isEmpty();

		verify(this.providers, times(1)).use("claude");
		verify(this.activity).record(eq(Kind.CHAT_PROVIDER), anyString(), anyString());
	}

	@Test
	@DisplayName("a switch that would be refused sends no code")
	void refusedSendsNothing() {
		when(this.providers.refusal("claude")).thenReturn(Optional.of("Already answering."));

		assertThatThrownBy(() -> this.service.propose("owner", "claude")).isInstanceOf(RefusedException.class);
		assertThat(this.sent).isEmpty();
	}

	@Test
	@DisplayName("a second request turned away leaves the first code doing what it said")
	void turnedAwayRequestKeepsTheFirst() {
		this.service.propose("owner", "claude");
		when(this.limiter.tryConfirmation(any())).thenReturn(false);
		assertThatThrownBy(() -> this.service.propose("owner", "antigravity")).isInstanceOf(RefusedException.class);

		this.service.confirm("owner", code());

		verify(this.providers).use("claude");
		verify(this.providers, never()).use("antigravity");
	}
}
