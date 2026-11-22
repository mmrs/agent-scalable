package capital.scalable.agent.console.controller;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * The console's entry points. Only the console port reaches them; on the MCP port the
 * security chain refuses them before they run.
 */
@Controller
public class ConsoleController {

	@GetMapping({ "/", "/console" })
	String root() {
		return "redirect:/console/reports";
	}

	/** The archive in a frame below the console's drawer; the archive's own files stay untouched. */
	@GetMapping("/console/reports")
	String reports() {
		return "console/reports";
	}

	/** The archive writes its own index; a directory request is answered with it. */
	@GetMapping({ "/console/report", "/console/report/" })
	String reportIndex() {
		return "forward:/console/report/index.html";
	}
}
