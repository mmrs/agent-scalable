package capital.scalable.agent.console;

import java.time.Duration;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.mail.MailSendException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;

import capital.scalable.agent.chat.service.AlertDeliveryService;
import capital.scalable.agent.console.service.LoginCodeDeliveryService;
import capital.scalable.agent.console.service.LoginCodeDeliveryService.Channel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** A code leaves by the channel asked for, and is never written anywhere else. */
@ExtendWith(OutputCaptureExtension.class)
class LoginCodeDeliveryServiceTest {

	private static final String CODE = "482913";

	@Test
	@DisplayName("a refused email reports failure and leaves no code in the log")
	void failureLeavesNoCode(CapturedOutput output) {
		JavaMailSender mail = mock(JavaMailSender.class);
		doThrow(new MailSendException("rejected message containing " + CODE))
				.when(mail).send(any(SimpleMailMessage.class));

		boolean sent = delivery(mail, "sender@gmail.com", "https://console.example")
				.send(Channel.EMAIL, "owner@example.com", CODE, Duration.ofMinutes(5));

		assertThat(sent).isFalse();
		assertThat(output.getAll()).contains("Console sign-in email not sent").doesNotContain(CODE);
	}

	@Test
	@DisplayName("no sender configured means no email, said plainly")
	void noSender() {
		boolean sent = delivery(mock(JavaMailSender.class), "", "")
				.send(Channel.EMAIL, "owner@example.com", CODE, Duration.ofMinutes(5));

		assertThat(sent).isFalse();
	}

	@Test
	@DisplayName("the email's link is built from the configured address, never the request")
	void linkUsesConfiguredUrl() {
		String text = delivery(mock(JavaMailSender.class), "sender@gmail.com", "https://console.example/")
				.emailText(CODE, Duration.ofMinutes(5));

		assertThat(text).contains("https://console.example/console/login/code?code=" + CODE)
				.contains("5 minutes");
	}

	private static LoginCodeDeliveryService delivery(JavaMailSender mail, String sender, String url) {
		@SuppressWarnings("unchecked")
		ObjectProvider<JavaMailSender> provider = mock(ObjectProvider.class);
		when(provider.getIfAvailable()).thenReturn(mail);
		return new LoginCodeDeliveryService(provider, sender, mock(AlertDeliveryService.class), url);
	}

	@Test
	@DisplayName("a sender with no password is not offered: every send would fail authentication")
	void noPasswordMeansNoEmail() {
		JavaMailSenderImpl mail = new JavaMailSenderImpl();
		mail.setUsername("sender@example.com");

		assertThat(delivery(mail, "sender@example.com", "").emailConfigured()).isFalse();
		mail.setPassword("app-password");
		assertThat(delivery(mail, "sender@example.com", "").emailConfigured()).isTrue();
	}
}
