package capital.scalable.agent.reports.service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

import capital.scalable.agent.reports.entity.AlertJournalEntity;
import capital.scalable.agent.reports.repository.AlertJournalRepository;

import lombok.extern.slf4j.Slf4j;

import org.springframework.util.StringUtils;

/**
 * A browsable page listing everything the agent has written.
 *
 * <p>{@code list_reports} answers the same question as data, which is the right shape for a model
 * and the wrong shape for a person with a bookmark. Both are kept deliberately: the tool is how the
 * agent finds a report, this is how the user does, and neither substitutes for the other.
 *
 * <p>Regenerated on every render rather than appended to, so a report deleted by hand disappears
 * from the index instead of becoming a dead link.
 */
@Slf4j
public class ArchiveIndexService {

	static final String FILENAME = "index.html";

	private static final int MOST_RECENT = 30;

	private static final DateTimeFormatter STAMP =
			DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm");

	private static final DateTimeFormatter SECTION =
			DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm");

	private final ReportArchiveService archive;

	private final ZoneId zone;

	private final AlertJournalRepository journal;

	public ArchiveIndexService(ReportArchiveService archive, ZoneId zone,
			AlertJournalRepository journal) {
		this.archive = archive;
		this.zone = zone;
		this.journal = journal;
	}

	/**
	 * Rewrite the index.
	 *
	 * <p>Never throws. The reports are the deliverable; failing a render because the table of
	 * contents could not be rewritten would lose the thing the user actually asked for.
	 */
	public void refresh() {
		try {
			Path root = this.archive.root();
			Files.createDirectories(root);
			Files.writeString(root.resolve(FILENAME), page(), StandardCharsets.UTF_8);
		}
		catch (IOException | RuntimeException ex) {
			log.warn("Could not rewrite {}: {}", FILENAME, ex.getMessage());
		}
	}

	private String page() {
		return """
				<!DOCTYPE html>
				<html lang="en"><head><meta charset="UTF-8">
				<meta name="viewport" content="width=device-width, initial-scale=1">
				<title>Portfolio Briefs</title>
				<style>
				 body { font-family: Georgia, serif; background:#f7f7f5; color:#1a1a1a;
				        margin:0; padding:40px 32px; }
				 .wrap { max-width:820px; margin:0 auto; }
				 h1 { font-weight:400; font-size:34px; margin:0 0 6px; }
				 .kicker { font-family:-apple-system,sans-serif; text-transform:uppercase;
				           letter-spacing:.08em; font-size:12px; font-weight:700; color:#c1440e; }
				 h2 { font-family:-apple-system,sans-serif; font-size:12px; text-transform:uppercase;
				      letter-spacing:.07em; color:#6b6b6b; margin:32px 0 10px; }
				 ul { list-style:none; padding:0; margin:0; }
				 li { padding:10px 0; border-bottom:1px solid #e6e4df; font-size:15px; }
				 a { color:#1a1a1a; text-decoration:none; }
				 a:hover { color:#c1440e; }
				 .dim { color:#6b6b6b; font-size:12px; font-family:-apple-system,sans-serif; }
				</style></head>
				<body><div class="wrap">
				  <div class="kicker">Scalable Portfolio Agent</div>
				  <h1>Briefs &amp; reports</h1>
				  <h2>Portfolio briefs</h2>
				  <ul>
				%s
				  </ul>
				  <h2>Realized P&amp;L</h2>
				  <ul>
				%s
				  </ul>
				  <h2>Market reports</h2>
				  <ul>
				%s
				  </ul>
				  <h2>Alert log</h2>
				  <ul>
				%s
				  </ul>
				</div></body></html>
				""".formatted(
						reports(ReportArchiveService.Kind.PORTFOLIO, true),
						reports(ReportArchiveService.Kind.PNL, false),
						reports(ReportArchiveService.Kind.MARKET, false),
						alerts());
	}

	private String reports(ReportArchiveService.Kind kind, boolean withTimestamp) {
		List<String> items = new ArrayList<>();
		for (ReportArchiveService.Stored stored : this.archive.list(kind)) {
			if (items.size() == MOST_RECENT) {
				break;
			}
			String name = stored.name();
			String stamp = withTimestamp
					? " <span class=\"dim\">"
							+ STAMP.format(stored.modified().atZone(this.zone)) + "</span>"
					: "";
			items.add("    <li><a href=\"" + escape(name) + "\">" + escape(stem(name)) + "</a>"
					+ stamp + "</li>");
		}
		return items.isEmpty() ? "    <li class=\"dim\">None yet.</li>" : String.join("\n", items);
	}

	/**
	 * The journal, rendered rather than linked.
	 *
	 * <p>It was a list of links to per-day markdown files. The journal lives in the database now,
	 * so there is no file to point at — and inlining it means the page carries the readings
	 * themselves rather than a promise of them.
	 */
	private String alerts() {
		if (Objects.isNull(this.journal)) {
			return "    <li class=\"dim\">None yet.</li>";
		}
		List<AlertJournalEntity> sections;
		try {
			sections = this.journal.recent(MOST_RECENT);
		}
		catch (RuntimeException ex) {
			// The index is a convenience; an unreachable database must not cost the reports above.
			return "    <li class=\"dim\">Unavailable.</li>";
		}
		if (sections.isEmpty()) {
			return "    <li class=\"dim\">None yet.</li>";
		}
		List<String> items = new ArrayList<>();
		for (AlertJournalEntity section : sections) {
			StringBuilder item = new StringBuilder("    <li><strong>")
					.append(escape(section.at().format(SECTION))).append("</strong> · ")
					.append(escape(section.sessionMode()));
			if (StringUtils.hasText(section.gapNote())) {
				item.append(" · <em>").append(escape(section.gapNote())).append("</em>");
			}
			item.append("<ul>");
			for (AlertJournalEntity.Entry entry : section.entries()) {
				item.append("<li><strong>").append(escape(entry.kind())).append("</strong> — ")
						.append(escape(entry.name())).append("<br/>")
						.append(escape(entry.headline())).append("</li>");
			}
			items.add(item.append("</ul></li>").toString());
		}
		return String.join("\n", items);
	}

	private static String stem(String filename) {
		int dot = filename.lastIndexOf('.');
		return dot <= 0 ? filename : filename.substring(0, dot);
	}

	/** A filename is user data — a report named with an apostrophe must not break the page. */
	private static String escape(String text) {
		return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
				.replace("\"", "&quot;");
	}
}
