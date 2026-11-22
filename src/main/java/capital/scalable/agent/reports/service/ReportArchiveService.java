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
import java.util.stream.Stream;
import java.util.function.Supplier;

import capital.scalable.agent.config.AgentProperties;
import capital.scalable.agent.config.ReportFilenames;
import capital.scalable.agent.config.FixtureRun;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Where reports are written, and how they are found again.
 *
 * <p>Filenames are dated so a directory listing sorts chronologically, and the pattern comes from
 * configuration — the same pattern the Python system uses, translated from strftime, so both wrote
 * the same names during the parallel run and neither overwrote the other under a different spelling.
 */
@Service
public class ReportArchiveService {

	/** The report kinds the system produces. */
	public enum Kind {
		PORTFOLIO,
		PNL,
		/** Trading volume, from the same cached trades as the P&L. */
		VOLUME,
		/** Net contribution and where the total goes; the broker's total and cash, nothing else. */
		PROJECTION,
		/** Money in and out, from the cached cash movements; no broker read. */
		CASH_FLOW,
		MARKET,
		/** The alert journal: a rendering of what the monitor already wrote, not a fresh reading. */
		ALERTS,
		/** Price change after each earnings report; one rolling file, from the store alone. */
		EARNINGS_REACTION
	}

	/** Read at each use, so changed filenames or the news count apply to the next report. */
	private final Supplier<AgentProperties> agent;

	private final Path root;

	/** The shared civil zone, so the index stamps entries in the zone their reports were built in. */
	private final ZoneId zone;

	/** Where reports are written — the alert journal lives beside them so both redirect together. */
	public Path root() {
		return this.root;
	}


	/** How many news items a brief may carry per instrument, from configuration. */
	public int maxNewsPerInstrument() {
		return this.agent.get().reports().maxNewsPerInstrument();
	}

	// Two constructors, so the injectable one must be named explicitly.
	@Autowired
	public ReportArchiveService(Supplier<AgentProperties> properties,
			@Value("${agent.broker.fixtures:}") String fixtures, ZoneId localZone) {
		this(properties, rootFor(properties.get().reports().outputDir(),
				FixtureRun.isFixtureRun(fixtures)), localZone);
	}

	/**
	 * Where reports are written, with fixture runs sent elsewhere.
	 *
	 * <p>A brief rendered from fixtures is indistinguishable from a real one in the output directory
	 * under today's date. The split belongs where the root is decided, not at each writer: the Python
	 * agent split per writer and {@code render_pnl} kept writing live after {@code render_report} stopped.
	 */
	static Path rootFor(String configured, boolean fixtureRun) {
		Path path = Path.of(configured);
		if (!fixtureRun) {
			return path;
		}
		// A sibling of whatever was configured, which keeps an absolute path absolute. Redirecting
		// the leading *name* segment instead — the Python agent's rule, which it needs for a nested
		// key — turned `/tmp/run/output` into the relative `tmp.offline/run/output`.
		return path.resolveSibling(path.getFileName().toString() + ".offline");
	}

	ReportArchiveService(Supplier<AgentProperties> properties, Path root, ZoneId zone) {
		this.agent = properties;
		this.root = root;
		this.zone = zone;
	}

	public String filenameFor(Kind kind, LocalDate date) {
		return DateTimeFormatter.ofPattern(patternFor(kind)).format(date);
	}

	/**
	 * A kind's own folder under the root, named for the report as its filename names it, so
	 * "Realized P&L" files sit in {@code Realized P&L/}. The index stays at the root.
	 */
	public Path folderFor(Kind kind) {
		return this.root.resolve(ReportFilenames.folderName(patternFor(kind)));
	}

	/** Where a kind's report for a date is, or would be, written. */
	public Path pathFor(Kind kind, LocalDate date) {
		return folderFor(kind).resolve(filenameFor(kind, date));
	}


	public Path write(Kind kind, LocalDate date, String html) {
		Path target = pathFor(kind, date);
		try {
			Files.createDirectories(target.getParent());
			Files.writeString(target, html, StandardCharsets.UTF_8);
		}
		catch (IOException ex) {
			throw new UncheckedIOException("could not write " + target, ex);
		}
		// Here rather than at each caller. Three tools write reports, and an index refreshed by
		// convention is one a fourth writer forgets — which shows up as a report that exists and
		// is unreachable from the page the user has bookmarked.
		new ArchiveIndexService(this, this.zone).refresh();
		return target;
	}

	/** Every report of a kind, newest first. */
	public List<Stored> list(Kind kind) {
		Path folder = folderFor(kind);
		if (!Files.isDirectory(folder)) {
			return List.of();
		}
		// Matched by the literal parts of the pattern rather than by a date-shaped glob: the
		// literal is what distinguishes a P/L report from a portfolio brief, and it cannot be
		// confused with a date.
		String marker = ReportFilenames.literalOf(patternFor(kind));
		try (Stream<Path> files = Files.list(folder)) {
			List<Stored> found = new ArrayList<>();
			files.filter(Files::isRegularFile)
					.filter(path -> marker.isEmpty() || path.getFileName().toString().contains(marker))
					.forEach(path -> found.add(new Stored(path, modifiedAt(path))));
			found.sort(Comparator.comparing(Stored::modified).reversed());
			return List.copyOf(found);
		}
		catch (IOException ex) {
			throw new UncheckedIOException("could not list " + folder, ex);
		}
	}

	/** Package-private so the index can read a report's date back out of its filename. */
	String patternFor(Kind kind) {
		return switch (kind) {
			case PORTFOLIO -> this.agent.get().reports().portfolioFilename();
			case PNL -> this.agent.get().reports().pnlFilename();
			case VOLUME -> this.agent.get().reports().volumeFilename();
			case PROJECTION -> this.agent.get().reports().projectionFilename();
			case CASH_FLOW -> this.agent.get().reports().cashFlowFilename();
			case MARKET -> this.agent.get().reports().marketFilename();
			case ALERTS -> this.agent.get().reports().alertsFilename();
			case EARNINGS_REACTION -> this.agent.get().reports().earningsReactionFilename();
		};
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
