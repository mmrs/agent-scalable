package capital.scalable.agent.console.controller;

import jakarta.servlet.http.HttpSession;
import java.time.Clock;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

import capital.scalable.agent.activity.entity.ActivityEventEntity.Kind;
import capital.scalable.agent.activity.service.ActivityService;
import capital.scalable.agent.config.AlertKind;
import capital.scalable.agent.console.ConsoleRememberMeServices;
import capital.scalable.agent.console.service.SignInService;
import capital.scalable.agent.push.service.BrowserPushService;

/**
 * The account and its sign-ins. Ending one makes every session holding it stop at its next
 * request; nothing here reaches the broker.
 */
@Controller
public class ProfileController {

	private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm",
			Locale.ROOT);

	/** One browser with notifications on, as the page shows it. */
	public record Browser(String id, String device, String since, String lastDelivered,
			/** The kinds it takes when not {@code every}; empty then means none. */
			List<String> kinds,
			/** Whether it takes every kind Settings allows. */
			boolean every,
			/** Until when it is paused, or null. */
			String pausedUntil) {
	}

	/** One sign-in as the page shows it. */
	public record Row(String series, String device, String startedAt, String lastUsedAt,
			boolean current) {
	}

	private final SignInService signIns;

	private final ZoneId zone;

	private final ActivityService activity;

	private final BrowserPushService push;

	private final Clock clock;

	public ProfileController(SignInService signIns, ZoneId localZone, ActivityService activity,
			BrowserPushService push, Clock clock) {
		this.clock = clock;
		this.signIns = signIns;
		this.activity = activity;
		this.push = push;
		this.zone = localZone;
	}

	@GetMapping("/console/profile")
	String profile(Authentication user, HttpSession session, Model model) {
		Object current = session.getAttribute(ConsoleRememberMeServices.SERIES);
		List<Row> rows = this.signIns.list(user.getName()).stream()
				.map(signIn -> new Row(signIn.series(),
						Objects.requireNonNullElse(signIn.device(), "Unknown device"),
						STAMP.format(signIn.startedAt().atZone(this.zone)),
						STAMP.format(signIn.lastUsedAt().atZone(this.zone)),
						signIn.series().equals(current)))
				.toList();
		model.addAttribute("address", user.getName());
		model.addAttribute("signIns", rows);
		model.addAttribute("zone", this.zone.getId());
		model.addAttribute("pushKey", this.push.publicKey());
		model.addAttribute("browsers", this.push.list().stream()
				.map(row -> new Browser(row.id(), Objects.requireNonNullElse(row.device(), "Unknown device"),
						STAMP.format(row.createdAt().atZone(this.zone)),
						Objects.isNull(row.lastDeliveredAt()) ? "never yet"
								: STAMP.format(row.lastDeliveredAt().atZone(this.zone)),
						Objects.isNull(row.kinds()) ? List.of() : row.kinds().stream().map(Enum::name).toList(),
						Objects.isNull(row.kinds()),
						Objects.nonNull(row.pausedUntil()) && this.clock.instant().isBefore(row.pausedUntil())
								? STAMP.format(row.pausedUntil().atZone(this.zone)) : null))
				.toList());
		model.addAttribute("kinds", Arrays.stream(AlertKind.values()).map(Enum::name).toList());
		return "console/profile";
	}

	@PostMapping("/console/profile/end")
	String end(Authentication user, @RequestParam String series) {
		this.signIns.list(user.getName()).stream().filter(signIn -> signIn.series().equals(series))
				.findFirst().ifPresent(signIn -> {
					this.signIns.end(user.getName(), series);
					this.activity.record(Kind.SIGN_IN_ENDED, "Ended the sign-in on "
							+ Objects.requireNonNullElse(signIn.device(), "Unknown device"), "you");
				});
		return "redirect:/console/profile";
	}

	@PostMapping("/console/profile/end-all")
	String endAll(Authentication user) {
		this.signIns.endAll(user.getName());
		this.activity.record(Kind.SIGNED_OUT_EVERYWHERE, "Signed out on every device", "you");
		return "redirect:/console/login?ended";
	}
}
