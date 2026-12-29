package capital.scalable.agent.console;

import java.net.http.HttpResponse;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.console.service.LoginCodeDeliveryService.Channel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The sign-in flow end to end, through the real chain and a real session. */
class ConsoleLoginTest extends ConsoleIT {

	@Test
	@DisplayName("the configured address gets a code by email and signs in with it, once")
	void configuredAddressSignsIn() throws Exception {
		HttpResponse<String> sent = requestCode(USER, "email");
		assertThat(sent.headers().firstValue("Location")).hasValueSatisfying(
				location -> assertThat(location).endsWith("/console/login/code?sent=email"));
		verify(this.delivery).send(eq(Channel.EMAIL), eq(USER), anyString(), any());
		String code = this.codes.getLast();
		assertThat(code).matches("\\d{6}");

		HttpResponse<String> verified = enterCode(code);
		assertThat(verified.headers().firstValue("Location")).hasValueSatisfying(
				location -> assertThat(location).endsWith("/console/reports"));

		this.browser = Browser.fresh();
		HttpResponse<String> reused = enterCode(code);
		assertThat(reused.headers().firstValue("Location")).hasValueSatisfying(
				location -> assertThat(location).endsWith("/console/login/code?error"));
	}

	@Test
	@DisplayName("Telegram is offered as the channel the user picks")
	void telegramChannel() throws Exception {
		HttpResponse<String> sent = requestCode(USER, "telegram");
		assertThat(sent.headers().firstValue("Location")).hasValueSatisfying(
				location -> assertThat(location).endsWith("/console/login/code?sent=telegram"));
		verify(this.delivery).send(eq(Channel.TELEGRAM), eq(USER), anyString(), any());
	}

	@Test
	@DisplayName("any other address gets the same page, and nothing is sent")
	void otherAddressGetsNothing() throws Exception {
		HttpResponse<String> sent = requestCode("stranger@example.com", "email");
		assertThat(sent.headers().firstValue("Location")).hasValueSatisfying(
				location -> assertThat(location).endsWith("/console/login/code?sent=email"));
		verify(this.delivery, never()).send(any(), anyString(), anyString(), any());
	}

	@Test
	@DisplayName("a failed send answers exactly as a stranger's address does, so it names no address")
	void failedSendLooksLikeAnyOther() throws Exception {
		when(this.delivery.send(any(), anyString(), anyString(), any())).thenReturn(false);
		HttpResponse<String> failed = requestCode(USER, "email");
		HttpResponse<String> stranger = requestCode("stranger@example.com", "email");

		assertThat(failed.headers().firstValue("Location")).hasValueSatisfying(
				location -> assertThat(location).endsWith("/console/login/code?sent=email"));
		assertThat(failed.headers().firstValue("Location"))
				.isEqualTo(stranger.headers().firstValue("Location"));
	}

	@Test
	@DisplayName("wrong codes up to the limit kill the code, even if it is entered right afterwards")
	void attemptsKillTheCode() throws Exception {
		requestCode(USER, "email");
		String code = this.codes.getLast();
		String wrong = code.equals("000000") ? "111111" : "000000";
		for (int attempt = 0; attempt < 5; attempt++) {
			assertThat(enterCode(wrong).headers().firstValue("Location")).hasValueSatisfying(
					location -> assertThat(location).endsWith("/console/login/code?error"));
		}
		assertThat(enterCode(code).headers().firstValue("Location")).hasValueSatisfying(
				location -> assertThat(location).endsWith("/console/login/code?error"));
	}

	@Test
	@DisplayName("a new code replaces the previous one")
	void newCodeReplacesOld() throws Exception {
		requestCode(USER, "email");
		String first = this.codes.getLast();
		requestCode(USER, "email");
		String second = this.codes.getLast();
		if (!first.equals(second)) {
			assertThat(enterCode(first).headers().firstValue("Location")).hasValueSatisfying(
					location -> assertThat(location).endsWith("/console/login/code?error"));
		}
		assertThat(enterCode(second).headers().firstValue("Location")).hasValueSatisfying(
				location -> assertThat(location).endsWith("/console/reports"));
	}

	@Test
	@DisplayName("a code request without the form's CSRF token is refused")
	void csrfIsRequired() throws Exception {
		HttpResponse<String> response = form(CONSOLE_PORT, "/console/login/send",
				java.util.Map.of("username", USER, "channel", "email"));
		assertThat(response.statusCode()).isEqualTo(403);
		verify(this.delivery, never()).send(any(), anyString(), anyString(), any());
	}

	@Test
	@DisplayName("with no mail sender the page offers Telegram alone; with one it offers both")
	void emailIsOfferedOnlyWhenConfigured() throws Exception {
		org.mockito.Mockito.when(this.delivery.emailConfigured()).thenReturn(false);
		assertThat(get(CONSOLE_PORT, "/console/login", false).body())
				.contains("Send code to Telegram").doesNotContain("Send code by email");

		org.mockito.Mockito.when(this.delivery.emailConfigured()).thenReturn(true);
		assertThat(get(CONSOLE_PORT, "/console/login", false).body())
				.contains("Send code to Telegram", "Send code by email");
	}

	@Test
	@DisplayName("each sign-in page carries its submit guard once: a second copy cancels the first press")
	void submitGuardIsThereOnce() throws Exception {
		for (String page : new String[] { "/console/login", "/console/login/code" }) {
			assertThat(get(CONSOLE_PORT, page, false).body()).as(page)
					.containsOnlyOnce("addEventListener('submit'");
		}
	}

	@Test
	@DisplayName("a signed-in visitor sent back to a sign-in page lands on the reports instead")
	void signedInSkipsTheSignInPages() throws Exception {
		signIn();

		for (String page : new String[] { "/console/login", "/console/login/code" }) {
			var response = get(CONSOLE_PORT, page, false);
			assertThat(response.statusCode()).as(page).isEqualTo(302);
			assertThat(response.headers().firstValue("Location")).as(page).hasValueSatisfying(
					location -> assertThat(location).endsWith("/console/reports"));
		}
	}

	@Test
	@DisplayName("with no working mail sender, a request for email is sent to Telegram instead")
	void emailFallsBackToTelegram() throws Exception {
		when(this.delivery.emailConfigured()).thenReturn(false);

		requestCode(USER, "email");

		verify(this.delivery).send(eq(Channel.TELEGRAM), eq(USER), anyString(), any());
	}
}
