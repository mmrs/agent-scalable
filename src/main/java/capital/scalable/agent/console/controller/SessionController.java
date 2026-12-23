package capital.scalable.agent.console.controller;

import org.springframework.beans.factory.annotation.Value;
import java.time.Duration;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

import lombok.extern.slf4j.Slf4j;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.data.domain.PageRequest;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;

import capital.scalable.agent.activity.entity.ActivityEventEntity.Kind;
import capital.scalable.agent.activity.repository.ActivityEventRepository;
import capital.scalable.agent.console.service.ConsoleSignInService;
import capital.scalable.agent.console.service.TelegramCodeHold.RefusedException;
import capital.scalable.agent.health.service.SessionStatusService;

/**
 * The broker session as the agent last recorded it, and the read-only sign-in /login starts,
 * behind a Telegram code. Viewing the page asks the broker nothing.
 */
@Slf4j
@Controller
public class SessionController {

	private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm",
			Locale.ROOT);

	private final SessionStatusService status;

	private final ConsoleSignInService signIn;

	private final ActivityEventRepository events;

	private final ZoneId zone;

	private final Clock clock;

	/** A sign-in older than this was stopped, even where a restart lost the word of it. */
	private final Duration timeout;

	public SessionController(SessionStatusService status, ConsoleSignInService signIn,
			ActivityEventRepository events, ZoneId localZone, Clock clock,
			@Value("${agent.broker.sign-in.timeout}") Duration timeout) {
		this.status = status;
		this.signIn = signIn;
		this.events = events;
		this.zone = localZone;
		this.clock = clock;
		this.timeout = timeout;
	}

	/** The earlier address of the page, which is in the app now; its data is {@code /console/api/session}. */
	@GetMapping("/console/session")
	String page(HttpServletRequest request) {
		return AppController.moved(request, "session");
	}

	/** The session as recorded, and where a sign-in started here stands; viewing it asks the broker nothing. */
	public record SessionData(Shown current, Attempt attempt, boolean signInAvailable, String signInHeld,
			String zone) {
	}

	@GetMapping("/console/api/session")
	@ResponseBody
	SessionData data(Authentication user) {
		return new SessionData(this.status.current()
				.map(now -> new Shown(stamp(now.signedInAt()), stamp(now.endsAt()), stamp(now.reminderAt()),
						Objects.isNull(now.remindedAt()) ? null : stamp(now.remindedAt()), now.ended(),
						Objects.isNull(now.endedAt()) ? null : stamp(now.endedAt()), now.mode(), now.readOnly()))
				.orElse(null),
				this.events.findByKindInOrderByAtDesc(
						List.of(Kind.BROKER_SIGN_IN, Kind.BROKER_SIGN_IN_ENDED), PageRequest.of(0, 1)).stream()
						.findFirst()
						.map(event -> new Attempt(event.id(), stamp(event.at()), event.summary(),
								event.kind() == Kind.BROKER_SIGN_IN
										&& this.clock.instant().isBefore(event.at().plus(this.timeout))))
						.orElse(null),
				this.signIn.available(), this.signIn.pending(user.getName()).map(this::stamp).orElse(null),
				this.zone.getId());
	}

	/** What confirming the code answers: the sign-in's link and what the CLI printed, or why none began. */
	public record Started(String message, String link, String error) {
	}

	/** The newest sign-in started or ended, as the page shows it; waiting while not yet ended. */
	public record Attempt(String id, String at, String summary, boolean waiting) {
	}

	/** The session's dates and declared mode as the page shows them. */
	public record Shown(String signedInAt, String endsAt, String reminderAt, String remindedAt, boolean ended,
			String endedAt, String mode, Boolean readOnly) {
	}

	@PostMapping("/console/session/sign-in")
	@ResponseBody
	Answer propose(Authentication user) {
		try {
			this.signIn.propose(user.getName());
			return Answer.done("");
		}
		catch (RefusedException ex) {
			return Answer.refused(ex.getMessage());
		}
		catch (RuntimeException ex) {
			log.warn("Sign-in request failed: {}", ex.getClass().getSimpleName());
			log.debug("Sign-in request failure", ex);
			return Answer.refused("That could not be done just now. Nothing was started; try again.");
		}
	}

	@PostMapping("/console/session/sign-in/confirm")
	@ResponseBody
	Started confirm(Authentication user, @RequestParam String code) {
		try {
			return this.signIn.confirm(user.getName(), code)
					.map(started -> new Started(started.message(), started.link(), ""))
					.orElseGet(() -> new Started("", null, "That code did not work. It may have expired or "
							+ "been used up; nothing was started. Ask again for a new code."));
		}
		catch (RefusedException ex) {
			return new Started("", null, ex.getMessage());
		}
		catch (RuntimeException ex) {
			log.warn("Sign-in confirm failed: {}", ex.getClass().getSimpleName());
			log.debug("Sign-in confirm failure", ex);
			return new Started("", null, "That could not be checked just now. Nothing is known to "
					+ "have started; the outcome, if any, arrives in Telegram.");
		}
	}

	@PostMapping("/console/session/sign-in/cancel")
	@ResponseBody
	Answer cancel(Authentication user) {
		this.signIn.cancel(user.getName());
		return Answer.done("Cancelled. Nothing was started.");
	}

	private String stamp(Instant at) {
		return STAMP.format(at.atZone(this.zone));
	}
}
