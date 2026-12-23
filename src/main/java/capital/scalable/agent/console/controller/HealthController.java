package capital.scalable.agent.console.controller;

import java.time.Clock;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ResponseBody;

import capital.scalable.agent.health.service.HealthService;
import capital.scalable.agent.health.service.HealthService.Section;

/** The agent's own health: process, host, database, settings, jobs and power. Read-only. */
@Controller
public class HealthController {

	private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm:ss",
			Locale.ROOT);

	/** What the page draws, as {@code /console/api/health} answers it. */
	public record HealthData(List<Section> sections, String overall, String now, String zone) {
	}

	private final HealthService health;

	private final ZoneId zone;

	private final Clock clock;

	public HealthController(HealthService health, ZoneId localZone, Clock clock) {
		this.health = health;
		this.zone = localZone;
		this.clock = clock;
	}

	/** The earlier address of the page, which is in the app now; its data is {@code /console/api/health}. */
	@GetMapping("/console/health")
	String page(HttpServletRequest request) {
		return AppController.moved(request, "health");
	}

	@GetMapping("/console/api/health")
	@ResponseBody
	HealthData data() {
		List<Section> sections = this.health.sections();
		String overall = sections.stream().anyMatch(section -> section.state().equals("error")) ? "error"
				: sections.stream().anyMatch(section -> section.state().equals("warn")) ? "warn" : "ok";
		return new HealthData(sections,
				overall,
				STAMP.format(this.clock.instant().atZone(this.zone)),
				this.zone.getId());
	}
}
