package capital.scalable.agent.console.controller;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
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

	private final ActivityService activity;

	public NotificationsController(BrowserPushService push, ActivityService activity) {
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
			@RequestParam String auth,
			@RequestHeader(value = "User-Agent", required = false) String agent) {
		if (!this.push.isConfigured()) {
			return ResponseEntity.status(409).build();
		}
		String device = SignInService.deviceOf(agent);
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
	String remove(@RequestParam String id) {
		recordOff(this.push.remove(id, null));
		return "redirect:/console/profile";
	}

	/** One test notification to every subscribed browser, waiting long enough to count them. */
	@PostMapping("/console/push/test")
	String test() {
		int delivered;
		try {
			delivered = this.push.notify("🧪 TEST notification",
					"Alerts will arrive in this browser like this.", "test").get(15, TimeUnit.SECONDS);
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			delivered = 0;
		}
		catch (ExecutionException | TimeoutException ex) {
			delivered = 0;
		}
		return "redirect:/console/profile?tested=" + delivered;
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
