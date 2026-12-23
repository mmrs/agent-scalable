package capital.scalable.agent.console.controller;

import java.nio.file.Files;
import java.nio.file.Path;

import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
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

	/** The old combined briefs page; each brief has its own page under Reports now. */
	@GetMapping("/console/briefs")
	String briefs() {
		return "redirect:/console/research";
	}
}
