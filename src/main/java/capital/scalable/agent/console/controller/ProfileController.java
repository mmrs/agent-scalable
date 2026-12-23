package capital.scalable.agent.console.controller;

import jakarta.servlet.http.HttpSession;
import java.time.Clock;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;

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

	/** The earlier address of the page, which is in the app now; its data is {@code /console/api/profile}. */
	@GetMapping("/console/profile")
	String page(HttpServletRequest request) {
		return AppController.moved(request, "profile");
	}

	/** Who is signed in where, and the browsers that take notifications; {@code pushKey} is blank where off. */
	public record ProfileData(String address, List<Row> signIns, String zone, String pushKey,
			List<Browser> browsers, List<String> kinds) {
	}

	@GetMapping("/console/api/profile")
	@ResponseBody
	ProfileData data(Authentication user, HttpSession session) {
		Object current = session.getAttribute(ConsoleRememberMeServices.SERIES);
		List<Row> rows = this.signIns.list(user.getName()).stream()
				.map(signIn -> new Row(signIn.series(),
						Objects.requireNonNullElse(signIn.device(), "Unknown device"),
						STAMP.format(signIn.startedAt().atZone(this.zone)),
						STAMP.format(signIn.lastUsedAt().atZone(this.zone)),
						signIn.series().equals(current)))
				.toList();
		List<Browser> browsers = this.push.list().stream()
				.map(row -> new Browser(row.id(), Objects.requireNonNullElse(row.device(), "Unknown device"),
						STAMP.format(row.createdAt().atZone(this.zone)),
						Objects.isNull(row.lastDeliveredAt()) ? "never yet"
								: STAMP.format(row.lastDeliveredAt().atZone(this.zone)),
						Objects.isNull(row.kinds()) ? List.of() : row.kinds().stream().map(Enum::name).toList(),
						Objects.isNull(row.kinds()),
						Objects.nonNull(row.pausedUntil()) && this.clock.instant().isBefore(row.pausedUntil())
								? STAMP.format(row.pausedUntil().atZone(this.zone)) : null))
				.toList();
		return new ProfileData(user.getName(), rows, this.zone.getId(),
				Objects.requireNonNullElse(this.push.publicKey(), ""), browsers,
				Arrays.stream(AlertKind.values()).map(Enum::name).toList());
	}

	@PostMapping("/console/profile/end")
	@ResponseBody
	Answer end(Authentication user, @RequestParam String series) {
		this.signIns.list(user.getName()).stream().filter(signIn -> signIn.series().equals(series))
				.findFirst().ifPresent(signIn -> {
					this.signIns.end(user.getName(), series);
					this.activity.record(Kind.SIGN_IN_ENDED, "Ended the sign-in on "
							+ Objects.requireNonNullElse(signIn.device(), "Unknown device"), "you");
				});
		return Answer.done("Signed out there.");
	}

	@PostMapping("/console/profile/end-all")
	String endAll(Authentication user) {
		this.signIns.endAll(user.getName());
		this.activity.record(Kind.SIGNED_OUT_EVERYWHERE, "Signed out on every device", "you");
		return "redirect:/console/login?ended";
	}
}
