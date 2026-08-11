package capital.scalable.agent.reports.service;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

import capital.scalable.agent.config.AgentProperties;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Where reports are written, and how they are found again.
 *
 * <p>Filenames are dated so a directory listing sorts chronologically, and the pattern comes from
 * configuration — the same pattern the Python system uses, translated from strftime, so both
 * implementations write the same names during the parallel run and neither overwrites the other's
 * work under a different spelling.
 */
@Service
public class ReportArchive {

	/** The report kinds the system produces. */
	public enum Kind {
		PORTFOLIO,
		PNL,
		MARKET
	}

	private final AgentProperties.ReportProperties properties;

	private final Path root;

	/** Where reports are written — the alert journal lives beside them so both redirect together. */
	public Path root() {
		return this.root;
	}

	/** How many news items a brief may carry per instrument, from configuration. */
	/** Whether the brief spends a quote call per watched name to fill its day-change column. */
	public boolean watchlistDayChange() {
		return Boolean.TRUE.equals(this.properties.watchlistDayChange());
	}

	public int maxNewsPerInstrument() {
		return this.properties.maxNewsPerInstrument();
	}

	// Two constructors, so the injectable one must be named explicitly.
	@Autowired
	public ReportArchive(AgentProperties properties,
			@org.springframework.beans.factory.annotation.Value("${agent.broker.fixtures:}")
			String fixtures) {
		this(properties, rootFor(properties.reports().outputDir(), !fixtures.isBlank()));
	}

	/**
	 * Where reports are written, with fixture runs sent elsewhere.
	 *
	 * <p>A brief rendered from fixtures is indistinguishable from a real one once it is sitting in
	 * the output directory under today's date, which is exactly where a real brief would go. The
	 * Python agent draws the same line, and had it drawn one directory later — {@code render_pnl}
	 * kept writing to the live path after {@code render_report} stopped — so the split belongs at
	 * the single place the root is decided rather than at each writer.
	 */
	static Path rootFor(String configured, boolean fixtureRun) {
		Path path = Path.of(configured);
		if (!fixtureRun) {
			return path;
		}
		// A sibling of whatever was configured, which keeps an absolute path absolute. The first
		// attempt redirected the leading *name* segment, mirroring the Python agent — where two
		// keys are configured (`output` and `output/alerts`) and the nested one has to move with
		// its parent. This side configures a single directory, so that rule bought nothing and
		// broke absolute paths: `/tmp/run/output` became the relative `tmp.offline/run/output`,
		// scattering reports under the working directory instead of where they were asked for.
		return path.resolveSibling(path.getFileName().toString() + ".offline");
	}

	ReportArchive(AgentProperties properties, Path root) {
		this.properties = properties.reports();
		this.root = root;
	}

	public String filenameFor(Kind kind, LocalDate date) {
		return DateTimeFormatter.ofPattern(patternFor(kind)).format(date);
	}

	public Path write(Kind kind, LocalDate date, String html) {
		Path target = this.root.resolve(filenameFor(kind, date));
		try {
			Files.createDirectories(this.root);
			Files.writeString(target, html, StandardCharsets.UTF_8);
		}
		catch (IOException ex) {
			throw new UncheckedIOException("could not write " + target, ex);
		}
		// Here rather than at each caller. Three tools write reports, and an index refreshed by
		// convention is one a fourth writer forgets — which shows up as a report that exists and
		// is unreachable from the page the user has bookmarked.
		new ArchiveIndex(this, ZoneId.systemDefault()).refresh();
		return target;
	}


	/** Every report of a kind, newest first. */
	public List<Stored> list(Kind kind) {
		if (!Files.isDirectory(this.root)) {
			return List.of();
		}
		// Matched by the literal parts of the pattern rather than by a date-shaped glob: the
		// literal is what distinguishes a P/L report from a portfolio brief, and it cannot be
		// confused with a date.
		String marker = literalOf(patternFor(kind));
		try (Stream<Path> files = Files.list(this.root)) {
			List<Stored> found = new ArrayList<>();
			files.filter(Files::isRegularFile)
					.filter(path -> marker.isEmpty() || path.getFileName().toString().contains(marker))
					.forEach(path -> found.add(new Stored(path, modifiedAt(path))));
			found.sort(Comparator.comparing(Stored::modified).reversed());
			return List.copyOf(found);
		}
		catch (IOException ex) {
			throw new UncheckedIOException("could not list " + this.root, ex);
		}
	}

	private String patternFor(Kind kind) {
		return switch (kind) {
			case PORTFOLIO -> this.properties.portfolioFilename();
			case PNL -> this.properties.pnlFilename();
			case MARKET -> this.properties.marketFilename();
		};
	}

	/** The quoted literal inside a pattern, which is what names the report kind. */
	static String literalOf(String pattern) {
		StringBuilder literal = new StringBuilder();
		boolean inside = false;
		for (int i = 0; i < pattern.length(); i++) {
			char character = pattern.charAt(i);
			if (character == '\'') {
				// Two quotes in a row are an escaped apostrophe, not a delimiter.
				if (inside && i + 1 < pattern.length() && pattern.charAt(i + 1) == '\'') {
					literal.append('\'');
					i++;
					continue;
				}
				inside = !inside;
				continue;
			}
			if (inside) {
				literal.append(character);
			}
		}
		return literal.toString().strip();
	}

	private static Instant modifiedAt(Path path) {
		try {
			return Files.getLastModifiedTime(path).toInstant();
		}
		catch (IOException ex) {
			return Instant.EPOCH;
		}
	}

	/** One report on disk. */
	public record Stored(Path path, Instant modified) {

		public String name() {
			return this.path.getFileName().toString();
		}
	}
}
