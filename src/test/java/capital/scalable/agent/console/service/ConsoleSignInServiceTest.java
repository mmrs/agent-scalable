package capital.scalable.agent.console.service;

import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.ArgumentMatchers.any;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.activity.service.ActivityService;
import capital.scalable.agent.chat.service.ChatSignInService;
import capital.scalable.agent.config.ConsoleProperties;
import capital.scalable.agent.console.service.TelegramCodeHold.RefusedException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("a console sign-in waits for its Telegram code, and one code starts one sign-in")
class ConsoleSignInServiceTest {

	private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-22T10:00:00Z"), ZoneOffset.UTC);

	private static final ConsoleProperties.Login LIMITS = new ConsoleProperties.Login("owner@example.com",
			Duration.ofMinutes(5), 3, 5, 100, Duration.ofMinutes(10), Duration.ofDays(14),
			Duration.ofSeconds(10), Duration.ofMinutes(1), 10_000, 20, 10_000);

	private final ChatSignInService chat = mock(ChatSignInService.class);

	private final LoginCodeDeliveryService delivery = mock(LoginCodeDeliveryService.class);

	private final ActivityService activity = mock(ActivityService.class);

	private final AtomicReference<String> sent = new AtomicReference<>();

	private ConsoleSignInService service(ChatSignInService signIn) {
		when(this.delivery.sendTelegram(anyString())).thenAnswer(call -> {
			this.sent.set(call.getArgument(0));
			return true;
		});
		return new ConsoleSignInService(signIn, new TelegramCodeHold(this.delivery, LIMITS,
				new LoginRateLimitService(LIMITS, CLOCK), CLOCK, "Nothing was started."),
				this.activity);
	}

	private String code() {
		return this.sent.get().lines().filter(line -> line.startsWith("Code: ")).findFirst().orElseThrow()
				.substring("Code: ".length());
	}

	@Test
	@DisplayName("the right code starts the sign-in once and hands the page its link")
	void codeStartsOnce() {
		when(this.chat.start(any())).thenReturn("🔑 Read-only sign-in started. Open the link, sign in and approve "
				+ "in the app:\nhttps://secure.scalable.capital/device?code=ABCD\nCode: ABCD-1234\nIt waits up to 10 minutes.");
		ConsoleSignInService service = service(this.chat);
		service.propose("owner");

		assertThat(service.confirm("owner", code())).hasValueSatisfying(started ->
				assertThat(started.link()).isEqualTo("https://secure.scalable.capital/device?code=ABCD"));
		assertThat(service.confirm("owner", code())).isEmpty();
		verify(this.chat, times(1)).start(any());
	}

	@Test
	@DisplayName("a wrong code starts nothing")
	void wrongCode() {
		ConsoleSignInService service = service(this.chat);
		service.propose("owner");
		String wrong = code().equals("000000") ? "111111" : "000000";

		assertThat(service.confirm("owner", wrong)).isEmpty();
		verify(this.chat, never()).start(any());
	}

	@Test
	@DisplayName("with no sign-in wired, no code is sent")
	void notWired() {
		ConsoleSignInService service = service(null);

		assertThat(service.available()).isFalse();
		assertThatThrownBy(() -> service.propose("owner")).isInstanceOf(RefusedException.class);
		verify(this.delivery, never()).sendTelegram(anyString());
	}

	@Test
	@DisplayName("a sign-in that never began is refused with its reason, and leaves no attempt to wait for")
	void notStartedIsRefused() {
		when(this.chat.start(any())).thenReturn(ChatSignInService.NOT_STARTED + ": `sc` is not on PATH");
		ConsoleSignInService service = service(this.chat);
		service.propose("owner");

		assertThatThrownBy(() -> service.confirm("owner", code())).isInstanceOf(RefusedException.class)
				.hasMessageContaining("not on PATH");
		verifyNoInteractions(this.activity);
	}
}
