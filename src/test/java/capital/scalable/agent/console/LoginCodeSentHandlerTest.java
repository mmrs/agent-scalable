package capital.scalable.agent.console;

import java.time.Duration;
import java.time.Instant;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import capital.scalable.agent.activity.service.ActivityService;
import capital.scalable.agent.console.service.LoginCodeDeliveryService;
import capital.scalable.agent.console.service.LoginCodeService;
import capital.scalable.agent.console.service.LoginCodeService.IssuedCode;
import capital.scalable.agent.console.service.LoginCodeService.Outcome;
import capital.scalable.agent.console.service.LoginRateLimitService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("every sign-in outcome answers with the same page")
class LoginCodeSentHandlerTest {

	private String answer(Outcome outcome) throws Exception {
		LoginCodeSentHandler handler = new LoginCodeSentHandler(mock(LoginCodeDeliveryService.class),
				Duration.ofMinutes(5), mock(ConsoleCodeSender.class), mock(LoginCodeService.class),
				mock(LoginRateLimitService.class), mock(ActivityService.class));
		MockHttpServletRequest request = new MockHttpServletRequest("POST", "/console/login/send");
		request.setParameter("channel", "telegram");
		MockHttpServletResponse response = new MockHttpServletResponse();
		handler.handle(request, response, new IssuedCode("123456", "x@example.com",
				Instant.parse("2026-11-21T10:05:00Z"), outcome));
		return response.getRedirectedUrl();
	}

	@Test
	@DisplayName("a spent hour, a stranger and a sent code all redirect alike, so none names the address")
	void outcomesAreAlike() throws Exception {
		assertThat(answer(Outcome.LIMITED)).isEqualTo(answer(Outcome.NOT_ALLOWED))
				.isEqualTo(answer(Outcome.ISSUED));
	}

	@Test
	@DisplayName("a spent hour is sent to Telegram only when claimed, and a refused task frees its claim")
	void spentHourIsToldWhenClaimed() throws Exception {
		LoginCodeDeliveryService delivery = mock(LoginCodeDeliveryService.class);
		ConsoleCodeSender sender = mock(ConsoleCodeSender.class);
		when(sender.submit(any())).thenAnswer(call -> {
			call.<Runnable>getArgument(0).run();
			return true;
		}).thenReturn(false);
		LoginRateLimitService limits = mock(LoginRateLimitService.class);
		when(limits.claimSpentNotice()).thenReturn(false, true, true);
		when(delivery.sendTelegram(LoginCodeDeliveryService.spentText())).thenReturn(true);
		LoginCodeSentHandler handler = new LoginCodeSentHandler(delivery, Duration.ofMinutes(5), sender,
				mock(LoginCodeService.class), limits, mock(ActivityService.class));
		IssuedCode spent = new IssuedCode("123456", "owner@example.com",
				Instant.parse("2026-11-21T10:05:00Z"), Outcome.LIMITED);

		for (int i = 0; i < 3; i++) {
			handler.handle(new MockHttpServletRequest(), new MockHttpServletResponse(), spent);
		}

		verify(sender, times(2)).submit(any());
		verify(delivery, times(1)).sendTelegram(LoginCodeDeliveryService.spentText());
		verify(limits).spentSent(true);
		verify(limits).spentSent(false);
	}

	@Test
	@DisplayName("an undelivered spent notice frees its claim, so the next refusal tries again")
	void undeliveredNoticeFreesItsClaim() throws Exception {
		LoginCodeDeliveryService delivery = mock(LoginCodeDeliveryService.class);
		ConsoleCodeSender sender = mock(ConsoleCodeSender.class);
		when(sender.submit(any())).thenAnswer(call -> {
			call.<Runnable>getArgument(0).run();
			return true;
		});
		LoginRateLimitService limits = mock(LoginRateLimitService.class);
		when(limits.claimSpentNotice()).thenReturn(true);
		when(delivery.sendTelegram(LoginCodeDeliveryService.spentText())).thenReturn(false);
		LoginCodeSentHandler handler = new LoginCodeSentHandler(delivery, Duration.ofMinutes(5), sender,
				mock(LoginCodeService.class), limits, mock(ActivityService.class));

		handler.handle(new MockHttpServletRequest(), new MockHttpServletResponse(), new IssuedCode(
				"123456", "owner@example.com", Instant.parse("2026-11-21T10:05:00Z"), Outcome.LIMITED));

		verify(limits).spentSent(false);
	}
}
