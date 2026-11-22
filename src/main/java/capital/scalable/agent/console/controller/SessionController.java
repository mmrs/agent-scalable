package capital.scalable.agent.console.controller;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

import lombok.extern.slf4j.Slf4j;

import org.springframework.data.domain.PageRequest;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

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

	private static final String PAGE = "redirect:/console/session";

	private final SessionStatusService status;

	private final ConsoleSignInService signIn;

	private final ActivityEventRepository events;

	private final ZoneId zone;

	public SessionController(SessionStatusService status, ConsoleSignInService signIn,
			ActivityEventRepository events, ZoneId localZone) {
		this.status = status;
		this.signIn = signIn;
		this.events = events;
		this.zone = localZone;
	}

	@GetMapping("/console/session")
	String session(Authentication user, Model model) {
		model.addAttribute("current", this.status.current()
				.map(now -> new Shown(stamp(now.signedInAt()), stamp(now.endsAt()), stamp(now.reminderAt()),
						Objects.isNull(now.remindedAt()) ? null : stamp(now.remindedAt()), now.ended(),
						Objects.isNull(now.endedAt()) ? null : stamp(now.endedAt()), now.mode(), now.readOnly()))
				.orElse(null));
		model.addAttribute("attempt", this.events.findByKindInOrderByAtDesc(
				List.of(Kind.BROKER_SIGN_IN, Kind.BROKER_SIGN_IN_ENDED), PageRequest.of(0, 1)).stream()
				.findFirst()
				.map(event -> new Attempt(event.id(), stamp(event.at()), event.summary(),
						event.kind() == Kind.BROKER_SIGN_IN))
				.orElse(null));
		model.addAttribute("signInAvailable", this.signIn.available());
		model.addAttribute("signInHeld", this.signIn.pending(user.getName()).map(this::stamp).orElse(null));
		model.addAttribute("zone", this.zone.getId());
		return "console/session";
	}

	/** The newest sign-in started or ended, as the page shows it; waiting while not yet ended. */
	record Attempt(String id, String at, String summary, boolean waiting) {
	}

	/** The session's dates and declared mode as the page shows them. */
	record Shown(String signedInAt, String endsAt, String reminderAt, String remindedAt, boolean ended,
			String endedAt, String mode, Boolean readOnly) {
	}

	@PostMapping("/console/session/sign-in")
	String propose(Authentication user, RedirectAttributes flash) {
		try {
			this.signIn.propose(user.getName());
		}
		catch (RefusedException ex) {
			flash.addFlashAttribute("error", ex.getMessage());
		}
		catch (RuntimeException ex) {
			log.warn("Sign-in request failed: {}", ex.getClass().getSimpleName());
			log.debug("Sign-in request failure", ex);
			flash.addFlashAttribute("error", "That could not be done just now. Nothing was started; try again.");
		}
		return PAGE;
	}

	@PostMapping("/console/session/sign-in/confirm")
	String confirm(Authentication user, @RequestParam String code, RedirectAttributes flash) {
		try {
			this.signIn.confirm(user.getName(), code).ifPresentOrElse(
					started -> {
						flash.addFlashAttribute("started", started.message());
						flash.addFlashAttribute("link", started.link());
					},
					() -> flash.addFlashAttribute("error", "That code did not work. It may have expired or "
							+ "been used up; nothing was started. Ask again for a new code."));
		}
		catch (RefusedException ex) {
			flash.addFlashAttribute("error", ex.getMessage());
		}
		catch (RuntimeException ex) {
			log.warn("Sign-in confirm failed: {}", ex.getClass().getSimpleName());
			log.debug("Sign-in confirm failure", ex);
			flash.addFlashAttribute("error", "That could not be checked just now. Nothing is known to "
					+ "have started; the outcome, if any, arrives in Telegram.");
		}
		return PAGE;
	}

	@PostMapping("/console/session/sign-in/cancel")
	String cancel(Authentication user, RedirectAttributes flash) {
		this.signIn.cancel(user.getName());
		flash.addFlashAttribute("cancelled", true);
		return PAGE;
	}

	private String stamp(Instant at) {
		return STAMP.format(at.atZone(this.zone));
	}
}
