package capital.scalable.agent.console.controller;

import java.time.Clock;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;

import capital.scalable.agent.health.service.HealthService;
import capital.scalable.agent.health.service.HealthService.Section;

/** The agent's own health: process, host, database, settings, jobs and power. Read-only. */
@Controller
public class HealthController {

	private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm:ss",
			Locale.ROOT);

	private final HealthService health;

	private final ZoneId zone;

	private final Clock clock;

	public HealthController(HealthService health, ZoneId localZone, Clock clock) {
		this.health = health;
		this.zone = localZone;
		this.clock = clock;
	}

	@GetMapping("/console/health")
	String health(Model model) {
		List<Section> sections = this.health.sections();
		String overall = sections.stream().anyMatch(section -> section.state().equals("error")) ? "error"
				: sections.stream().anyMatch(section -> section.state().equals("warn")) ? "warn" : "ok";
		model.addAttribute("sections", sections);
		model.addAttribute("overall", overall);
		model.addAttribute("now", STAMP.format(this.clock.instant().atZone(this.zone)));
		model.addAttribute("zone", this.zone.getId());
		return "console/health";
	}
}
