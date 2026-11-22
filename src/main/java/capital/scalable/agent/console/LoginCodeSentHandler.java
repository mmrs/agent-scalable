package capital.scalable.agent.console;

import lombok.extern.slf4j.Slf4j;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Duration;

import org.springframework.security.authentication.ott.OneTimeToken;
import org.springframework.security.web.authentication.ott.OneTimeTokenGenerationSuccessHandler;

import capital.scalable.agent.activity.entity.ActivityEventEntity.Kind;
import capital.scalable.agent.activity.service.ActivityService;
import capital.scalable.agent.console.service.LoginCodeDeliveryService;
import capital.scalable.agent.console.service.LoginCodeDeliveryService.Channel;
import capital.scalable.agent.console.service.LoginCodeService;
import capital.scalable.agent.console.service.LoginRateLimitService;
import capital.scalable.agent.console.service.LoginCodeService.IssuedCode;
import capital.scalable.agent.console.service.LoginCodeService.Outcome;

/**
 * Delivers an issued code, and answers every request for one with the same page.
 *
 * <p>An address that may not sign in gets "check your email" too: no database write or send waits
 * before the answer for any address. The configured one still takes the limiter's lock
 * and hands the sender its tasks, which is in-memory work a network round trip hides.
 */
@Slf4j
public class LoginCodeSentHandler implements OneTimeTokenGenerationSuccessHandler {

	static final String SENT = "/console/login/code?sent=";

	private final LoginCodeDeliveryService delivery;

	private final Duration ttl;

	/** Stores and sends in the background, so no outcome waits on the database or a send. */
	private final ConsoleCodeSender sender;

	private final LoginCodeService codes;

	private final LoginRateLimitService limits;

	private final ActivityService activity;

	public LoginCodeSentHandler(LoginCodeDeliveryService delivery, Duration ttl,
			ConsoleCodeSender sender, LoginCodeService codes, LoginRateLimitService limits,
			ActivityService activity) {
		this.codes = codes;
		this.limits = limits;
		this.activity = activity;
		this.delivery = delivery;
		this.ttl = ttl;
		this.sender = sender;
	}

	@Override
	public void handle(HttpServletRequest request, HttpServletResponse response, OneTimeToken token)
			throws IOException {
		// Without a working sender an email request goes to Telegram, never to a send bound to fail.
		Channel asked = Channel.of(request.getParameter("channel"));
		Channel channel = asked == Channel.EMAIL && !this.delivery.emailConfigured()
				? Channel.TELEGRAM : asked;
		String sent = SENT + channel.name().toLowerCase();
		Outcome outcome = token instanceof IssuedCode issued ? issued.outcome() : Outcome.NOT_ALLOWED;
		// The same answer for every address, with every write, send and log line after it. What
		// still differs is in-memory work, far below what a network round trip lets anyone see.
		switch (outcome) {
			case NOT_ALLOWED -> response.sendRedirect(ConsolePaths.to(request, sent));
			case LIMITED -> {
				// The same page as a send: the owner's hour being spent must not show to anyone. The
				// owner hears it on Telegram, at most once an hour; the attempt is what is logged.
				if (this.limits.claimSpentNotice() && !this.sender.submit(this::spent)) {
					this.limits.spentSent(false);
				}
				response.sendRedirect(ConsolePaths.to(request, sent));
			}
			case ISSUED -> {
				String address = token.getUsername();
				String code = token.getTokenValue();
				this.sender.submit(() -> {
					// Stored first on this same thread; a code that failed to store is not sent.
					if (!this.codes.holds(address, code)) {
						log.warn("Console sign-in code not sent: it could not be stored");
					}
					else if (!this.delivery.send(channel, address, code, this.ttl)) {
						log.warn("Console sign-in code not delivered by {}", channel);
					}
				});
				response.sendRedirect(ConsolePaths.to(request, sent));
			}
		}
	}


	/** The claimed notice, on the sender's thread; a task the sender refused frees its claim above. */
	private void spent() {
		boolean delivered = false;
		try {
			delivered = this.delivery.sendTelegram(LoginCodeDeliveryService.spentText());
		}
		finally {
			this.limits.spentSent(delivered);
		}
		if (this.limits.recordSpent()) {
			this.activity.record(Kind.CODES_SPENT, "The hour's sign-in codes were used up; the Telegram "
					+ "notice was " + (delivered ? "sent" : "not delivered"), "system");
		}
		if (delivered) {
			log.info("Console sign-in codes spent for the hour; the owner was told");
		}
		else {
			log.warn("Console sign-in codes spent for the hour; the notice was not delivered, and the "
					+ "next refusal tries again");
		}
	}
}
