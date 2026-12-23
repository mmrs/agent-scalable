package capital.scalable.agent.console.controller;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.springframework.core.io.ClassPathResource;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;

import capital.scalable.agent.activity.entity.ActivityEventEntity.Kind;
import capital.scalable.agent.activity.service.ActivityService;
import capital.scalable.agent.config.AlertKind;
import capital.scalable.agent.console.service.SignInService;
import capital.scalable.agent.push.service.BrowserPushService;

/**
 * Browser notifications: the service worker that shows them, the manifest and icons an iPhone
 * needs to install the console, and turning them on and off for a browser. The Profile page
 * carries the controls; nothing here reaches the broker.
 */
@Controller
public class NotificationsController {

	/** Read once: it is part of the jar, and a browser checks it for updates on every visit. */
	private final String worker = read("console/sw.js");

	/** The Home Screen icons, by request path; the console's mark, edge to edge. */
	private final Map<String, byte[]> icons = Map.of(
			"/console/icon-180.png", bytes("console/icons/icon-180.png"),
			"/console/icon-192.png", bytes("console/icons/icon-192.png"),
			"/console/icon-512.png", bytes("console/icons/icon-512.png"));

	private final BrowserPushService push;

	private final Clock clock;

	private final ActivityService activity;

	public NotificationsController(BrowserPushService push, ActivityService activity, Clock clock) {
		this.clock = clock;
		this.push = push;
		this.activity = activity;
	}

	/** Public, as a browser fetches it outside the page; it holds no data, only the handlers. */
	@GetMapping("/console/sw.js")
	ResponseEntity<String> worker() {
		return ResponseEntity.ok().contentType(MediaType.valueOf("text/javascript"))
				.cacheControl(CacheControl.noCache()).body(this.worker);
	}

	/**
	 * What "Add to Home Screen" reads: an iPhone receives notifications only for a site added
	 * there. Public, as a browser fetches it without the session; it names paths, nothing more.
	 */
	@GetMapping("/console/manifest.webmanifest")
	ResponseEntity<Map<String, Object>> manifest(HttpServletRequest request) {
		String base = request.getContextPath() + "/console/";
		Map<String, Object> manifest = new LinkedHashMap<>();
		manifest.put("name", "Portfolio Agent");
		manifest.put("short_name", "Portfolio");
		manifest.put("start_url", base + "reports");
		manifest.put("scope", base);
		manifest.put("display", "standalone");
		manifest.put("background_color", "#0b0d12");
		manifest.put("theme_color", "#0b0d12");
		manifest.put("icons", List.of(
				Map.of("src", base + "icon-192.png", "sizes", "192x192", "type", "image/png"),
				Map.of("src", base + "icon-512.png", "sizes", "512x512", "type", "image/png"),
				Map.of("src", base + "icon-512.png", "sizes", "512x512", "type", "image/png",
						"purpose", "maskable")));
		return ResponseEntity.ok().contentType(MediaType.valueOf("application/manifest+json"))
				.cacheControl(CacheControl.noCache()).body(manifest);
	}

	@GetMapping({ "/console/icon-180.png", "/console/icon-192.png", "/console/icon-512.png" })
	ResponseEntity<byte[]> icon(HttpServletRequest request) {
		byte[] icon = this.icons.get(request.getServletPath());
		return Objects.isNull(icon) ? ResponseEntity.notFound().build()
				: ResponseEntity.ok().contentType(MediaType.IMAGE_PNG)
						.cacheControl(CacheControl.maxAge(Duration.ofDays(7))).body(icon);
	}

	@PostMapping("/console/push/subscribe")
	@ResponseBody
	ResponseEntity<Void> subscribe(@RequestParam String endpoint, @RequestParam String p256dh,
			@RequestParam String auth, @RequestParam(defaultValue = "false") boolean app,
			@RequestHeader(value = "User-Agent", required = false) String agent) {
		if (!this.push.isConfigured()) {
			return ResponseEntity.status(409).build();
		}
		// A Home Screen app and its browser subscribe apart and both notify, so each is named.
		String device = SignInService.deviceOf(agent) + (app ? " · app" : "");
		try {
			boolean known = this.push.list().stream()
					.anyMatch(row -> row.endpoint().equals(endpoint));
			this.push.subscribe(new BrowserPushService.Request(endpoint, p256dh, auth), device);
			if (!known) {
				this.activity.record(Kind.NOTIFICATIONS_ON, "Turned on notifications on " + device, "you");
			}
			return ResponseEntity.noContent().build();
		}
		catch (IllegalArgumentException ex) {
			return ResponseEntity.badRequest().build();
		}
	}

	/** The browser itself turning notifications off: it knows its endpoint, not the row. */
	@PostMapping("/console/push/unsubscribe")
	@ResponseBody
	ResponseEntity<Void> unsubscribe(@RequestParam String endpoint) {
		recordOff(this.push.remove(null, endpoint));
		return ResponseEntity.noContent().build();
	}

	/** A browser removed from the list, which need not be the one doing the removing. */
	@PostMapping("/console/push/remove")
	@ResponseBody
	Answer remove(@RequestParam String id) {
		recordOff(this.push.remove(id, null));
		return Answer.done("Removed: that browser gets no more notifications.");
	}

	/** One test notification, to one browser or to all, waiting long enough to count them. */
	@PostMapping("/console/push/test")
	@ResponseBody
	Answer test(@RequestParam(required = false) String id) {
		int delivered;
		try {
			delivered = this.push.test(id, "🧪 TEST notification",
					"Alerts will arrive in this browser like this.").get(15, TimeUnit.SECONDS);
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			delivered = 0;
		}
		catch (ExecutionException | TimeoutException ex) {
			delivered = 0;
		}
		return delivered > 0
				? Answer.done("Test sent to " + delivered + (delivered == 1 ? " browser." : " browsers.")
						+ " It should appear within a few seconds.")
				: Answer.refused("No browser took the test notification. Turn notifications on first.");
	}

	/** A push service that no longer knows a browser drops its row while a page still lists it. */
	private static final String GONE = "That browser no longer gets notifications. Turn them on there again.";

	/** Holds one browser's notifications for a while, or resumes it with zero hours. */
	@PostMapping("/console/push/pause")
	@ResponseBody
	Answer pause(@RequestParam String id, @RequestParam int hours) {
		int held = Math.min(hours, 24 * 30);
		Instant until = held <= 0 ? null : this.clock.instant().plus(Duration.ofHours(held));
		String device = this.push.pause(id, until);
		if (Objects.isNull(device)) {
			return Answer.refused(GONE);
		}
		this.activity.record(Objects.isNull(until) ? Kind.NOTIFICATIONS_ON : Kind.NOTIFICATIONS_OFF,
				Objects.isNull(until) ? "Resumed notifications on " + device
						: "Paused notifications on " + device + " for " + held + " h", "you");
		return Answer.done(Objects.isNull(until) ? "Resumed." : "Paused.");
	}

	/** The kinds one browser takes: all ticked takes every kind Settings allows, none takes none. */
	@PostMapping("/console/push/kinds")
	@ResponseBody
	Answer kinds(@RequestParam String id, @RequestParam(required = false) List<AlertKind> kind) {
		// An unticked box is simply absent from the form, so none ticked arrives as no parameter.
		Set<AlertKind> chosen = Objects.isNull(kind) || kind.isEmpty() ? EnumSet.noneOf(AlertKind.class)
				: EnumSet.copyOf(kind);
		String device = this.push.setKinds(id, chosen);
		if (Objects.isNull(device)) {
			return Answer.refused(GONE);
		}
		String taken = chosen.containsAll(EnumSet.allOf(AlertKind.class)) ? "every kind"
				: chosen.isEmpty() ? "no kind" : chosen.toString().replaceAll("[\\[\\]]", "");
		this.activity.record(chosen.isEmpty() ? Kind.NOTIFICATIONS_OFF : Kind.NOTIFICATIONS_ON,
				"Notifications on " + device + " now take " + taken, "you");
		return Answer.done("Saved.");
	}

	private void recordOff(String device) {
		if (Objects.nonNull(device)) {
			this.activity.record(Kind.NOTIFICATIONS_OFF, "Turned off notifications on " + device, "you");
		}
	}

	private static String read(String path) {
		return new String(bytes(path), StandardCharsets.UTF_8);
	}

	private static byte[] bytes(String path) {
		try {
			return new ClassPathResource(path).getContentAsByteArray();
		}
		catch (IOException ex) {
			throw new UncheckedIOException(path + " is missing from the jar", ex);
		}
	}
}
