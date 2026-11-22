package capital.scalable.agent.console.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import capital.scalable.agent.reports.service.ReportArchiveService;

/**
 * The report archive under {@code /console/report/}, served as files, read-only.
 *
 * <p>A resource handler rather than a controller that opens paths: it answers GET and HEAD only,
 * lists no directories, and refuses any path that resolves outside the location, encoded
 * {@code ..} included. Its relative links keep working because the tree is served whole.
 */
@Configuration
public class ConsoleReportConfiguration implements WebMvcConfigurer {

	static final String PATH = "/console/report/";

	private final ReportArchiveService archive;

	public ConsoleReportConfiguration(ReportArchiveService archive) {
		this.archive = archive;
	}

	@Override
	public void addResourceHandlers(ResourceHandlerRegistry registry) {
		registry.addResourceHandler(PATH + "**")
				.addResourceLocations(this.archive.root().toAbsolutePath().normalize().toUri().toString());
	}
}
