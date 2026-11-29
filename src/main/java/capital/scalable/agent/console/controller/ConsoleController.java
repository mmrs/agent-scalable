package capital.scalable.agent.console.controller;

import java.nio.file.Files;
import java.nio.file.Path;

import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

import capital.scalable.agent.reports.service.ReportArchiveService;

/**
 * The console's entry points. Only the console port reaches them; on the MCP port the
 * security chain refuses them before they run.
 */
@Controller
public class ConsoleController {

	private final ReportArchiveService archive;

	public ConsoleController(ReportArchiveService archive) {
		this.archive = archive;
	}

	@GetMapping({ "/", "/console" })
	String root() {
		return "redirect:/console/reports";
	}

	/** The archive in a frame below the console's drawer; the archive's own files stay untouched. */
	@GetMapping("/console/reports")
	String reports() {
		return "console/reports";
	}

	/**
	 * The archive writes its own index; a directory request is answered with it. Served here, not
	 * forwarded: a forward lost the published prefix on a request that arrived carrying it.
	 */
	@GetMapping({ "/console/report", "/console/report/" })
	ResponseEntity<Resource> reportIndex() {
		Path index = this.archive.root().resolve("index.html");
		if (!Files.isReadable(index)) {
			return ResponseEntity.notFound().build();
		}
		// Stated as a file handler would: the console reloads the index when this moves.
		return ResponseEntity.ok().contentType(MediaType.TEXT_HTML)
				.lastModified(index.toFile().lastModified())
				.body(new FileSystemResource(index));
	}
}
