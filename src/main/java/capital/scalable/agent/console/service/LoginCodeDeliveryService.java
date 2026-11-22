package capital.scalable.agent.console.service;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Objects;

import lombok.extern.slf4j.Slf4j;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.util.StringUtils;

import capital.scalable.agent.chat.service.AlertDeliveryService;

/**
 * Sends a sign-in code by email or to the authorised Telegram chat, and the settings
 * confirmation code to that chat.
 *
 * <p>The code never reaches a log: failures are logged by kind, not by message. The Telegram path
 * is this application's own code, not the chat model.
 */
@Slf4j
public class LoginCodeDeliveryService {

	/** Where a code may go; the page offers both. */
	public enum Channel {
		EMAIL, TELEGRAM;

		public static Channel of(String requested) {
			return "telegram".equalsIgnoreCase(requested) ? TELEGRAM : EMAIL;
		}
	}

	private final ObjectProvider<JavaMailSender> mail;

	private final String sender;

	private final AlertDeliveryService telegram;

	private final String publicUrl;

	public LoginCodeDeliveryService(ObjectProvider<JavaMailSender> mail, String sender,
			AlertDeliveryService telegram, String publicUrl) {
		this.mail = mail;
		this.sender = Objects.toString(sender, "");
		this.telegram = telegram;
		this.publicUrl = Objects.toString(publicUrl, "").replaceAll("/+$", "");
	}

	/** Whether a mail sender is set up; without one the sign-in page offers Telegram alone. */
	public boolean emailConfigured() {
		JavaMailSender mail = this.mail.getIfAvailable();
		// The mail bean always exists; without a password every send would fail authentication.
		return Objects.nonNull(mail) && StringUtils.hasText(this.sender)
				&& (!(mail instanceof JavaMailSenderImpl impl) || StringUtils.hasText(impl.getPassword()));
	}

	/** Whether the code left; false is logged by the caller, never retried silently. */
	public boolean send(Channel channel, String address, String code, Duration ttl) {
		return switch (channel) {
			case EMAIL -> email(address, code, ttl);
			case TELEGRAM -> this.telegram.notifyOperational(telegramText(code, ttl)).sent() > 0;
		};
	}

	/** A message to the authorised chat through this application's own path; false if none left. */
	public boolean sendTelegram(String text) {
		return this.telegram.notifyOperational(text).sent() > 0;
	}

	private boolean email(String address, String code, Duration ttl) {
		JavaMailSender sender = this.mail.getIfAvailable();
		if (Objects.isNull(sender) || !StringUtils.hasText(this.sender)) {
			log.warn("Console sign-in email not sent: no mail sender is configured");
			return false;
		}
		SimpleMailMessage message = new SimpleMailMessage();
		message.setFrom(this.sender);
		message.setTo(address);
		message.setSubject("Console sign-in code");
		message.setText(emailText(code, ttl));
		try {
			sender.send(message);
			return true;
		}
		catch (RuntimeException ex) {
			// The exception's class only: a mail error can echo the message it refused.
			log.warn("Console sign-in email not sent: {}", ex.getClass().getSimpleName());
			return false;
		}
	}

	public String emailText(String code, Duration ttl) {
		StringBuilder text = new StringBuilder()
				.append("Your console sign-in code is ").append(code).append(".\n\n")
				.append("It works once, for ").append(ttl.toMinutes()).append(" minutes.\n");
		if (StringUtils.hasText(this.publicUrl)) {
			text.append("\nOr open: ").append(this.publicUrl).append("/console/login/code?code=")
					.append(URLEncoder.encode(code, StandardCharsets.UTF_8))
					.append("\n(you will still press Sign in)\n");
		}
		return text.append("\nIf you did not ask for this, ignore it.\n").toString();
	}

	/** Said to the owner alone, out of band, so a page that answers everyone alike hides nothing from them. */
	public static String spentText() {
		return "🔐 Console sign-in: this hour's codes are used up, so none are sent until it passes. "
				+ "If that was not you, someone knows the sign-in address; changing CONSOLE_EMAIL and restarting ends it.";
	}

	public static String telegramText(String code, Duration ttl) {
		return "🔐 Console sign-in code: " + code + "\nWorks once, for " + ttl.toMinutes()
				+ " minutes. If you did not ask for it, ignore it.";
	}
}
