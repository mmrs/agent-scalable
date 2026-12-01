package capital.scalable.agent.reports.service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

import lombok.extern.slf4j.Slf4j;


/**
 * A browsable page listing everything the agent has written.
 *
 * <p>{@code report_list} answers the same question as data, which is the right shape for a model
 * and the wrong shape for a person with a bookmark. Both are kept deliberately: the tool is how the
 * agent finds a report, this is how the user does, and neither substitutes for the other.
 *
 * <p>Regenerated on every render rather than appended to, so a report deleted by hand disappears
 * from the index instead of becoming a dead link.
 *
 * <p>Built for a phone: one chronological list, a filter row that fits a thumb, the latest few
 * first and the rest behind "Show older".
 *
 * <p>Every report is in the markup and the filter and buttons only hide rows, so with script refused
 * the page still lists everything.
 */
@Slf4j
public class ArchiveIndexService {

	static final String FILENAME = "index.html";

	private static final DateTimeFormatter STAMP =
			DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm");

	private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");

	/** The date as a reader wants it, and the weekday that says whether a gap was a weekend. */
	private static final DateTimeFormatter ROW_DATE =
			DateTimeFormatter.ofPattern("dd.MM.yyyy", Locale.ENGLISH);

	private static final DateTimeFormatter ROW_DAY =
			DateTimeFormatter.ofPattern("EEE", Locale.ENGLISH);

	private final ReportArchiveService archive;

	private final ZoneId zone;

	public ArchiveIndexService(ReportArchiveService archive, ZoneId zone) {
		this.archive = archive;
		this.zone = zone;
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

	/** The cards' and chips' order, the user's choice; a kind missing here would not be shown. */
	static final List<ReportArchiveService.Kind> ORDER = List.of(ReportArchiveService.Kind.PNL,
			ReportArchiveService.Kind.PROJECTION, ReportArchiveService.Kind.PORTFOLIO,
			ReportArchiveService.Kind.MARKET, ReportArchiveService.Kind.CASH_FLOW,
			ReportArchiveService.Kind.VOLUME, ReportArchiveService.Kind.EARNINGS_REACTION,
			ReportArchiveService.Kind.ALERTS);

	/** One report on disk, as the page needs it. */
	private record Row(ReportArchiveService.Kind kind, String href, String name, LocalDate date,
			Instant modified) {

		String slug() {
			return switch (this.kind) {
				case PORTFOLIO -> "brief";
				case PNL -> "pnl";
				case VOLUME -> "volume";
				case PROJECTION -> "projection";
				case CASH_FLOW -> "cashflow";
				case MARKET -> "market";
				case ALERTS -> "alerts";
				case EARNINGS_REACTION -> "reaction";
			};
		}

		String label() {
			return switch (this.kind) {
				case PORTFOLIO -> "Portfolio Brief";
				case PNL -> "Realized P&L";
				case VOLUME -> "Trading Volume";
				case PROJECTION -> "Projection";
				case CASH_FLOW -> "Cash Flow";
				case MARKET -> "Market Report";
				case ALERTS -> "Alert Journal";
				case EARNINGS_REACTION -> "Earnings Reaction";
			};
		}

		/** What the pager sorts on: the report's own day, with the write time breaking ties. */
		Instant order() {
			return Objects.isNull(this.date) ? this.modified
					: this.date.atStartOfDay(ZoneId.of("UTC")).toInstant();
		}
	}

	private String page() {
		List<Row> rows = rows();
		return HEAD
				+ header(rows)
				+ latest(rows)
				+ controls(rows)
				+ reportList(rows)
				+ FOOT;
	}

	/** Every report of every kind, newest first. */
	private List<Row> rows() {
		List<Row> rows = new ArrayList<>();
		for (ReportArchiveService.Kind kind : ReportArchiveService.Kind.values()) {
			DateTimeFormatter pattern =
					DateTimeFormatter.ofPattern(this.archive.patternFor(kind), Locale.ENGLISH);
			for (ReportArchiveService.Stored stored : this.archive.list(kind)) {
				// Relative to the root, where the index lives, with '/' whatever the platform.
				String href = this.archive.root().relativize(stored.path()).toString()
						.replace('\\', '/');
				rows.add(new Row(kind, href, stored.name(), dateOf(stored.name(), pattern),
						stored.modified()));
			}
		}
		rows.sort(Comparator.comparing(Row::order).thenComparing(Row::modified).reversed());
		return rows;
	}

	/**
	 * The report's own date, read back out of its filename.
	 *
	 * <p>A brief rendered late on the 24th is still the 24th's brief; the file's modification time
	 * is not what the reader is scanning for.
	 *
	 * <p>Null when the name does not parse, and the row falls back to the filename rather than
	 * being skipped.
	 */
	private static LocalDate dateOf(String filename, DateTimeFormatter pattern) {
		try {
			return LocalDate.parse(filename, pattern);
		}
		catch (DateTimeParseException ex) {
			return null;
		}
	}

	private String header(List<Row> rows) {
		String count = rows.size() == 1 ? "1 report" : rows.size() + " reports";
		// The newest write rather than the clock: this class has no Clock, and "when did the agent
		// last write anything" is the question the line answers anyway.
		String newest = rows.stream().map(Row::modified).max(Comparator.naturalOrder())
				.map(at -> " · last written " + escape(STAMP.format(at.atZone(this.zone))))
				.orElse("");
		return """
				<header class="top">
				 <div class="wrap brand">
				  <div class="mark"><svg viewBox="0 0 640 640" xmlns="http://www.w3.org/2000/svg" role="img" aria-label="Portfolio Agent"><defs><linearGradient id="pa-bg" x1="0" y1="0" x2="1" y2="1"><stop offset="0" stop-color="#16202b"/><stop offset="1" stop-color="#0a1117"/></linearGradient><clipPath id="pa-tile"><rect width="640" height="640" rx="128"/></clipPath><radialGradient id="pa-glow"><stop offset="0" stop-color="#5bedaf" stop-opacity=".55"/><stop offset="1" stop-color="#5bedaf" stop-opacity="0"/></radialGradient></defs><rect width="640" height="640" rx="128" fill="url(#pa-bg)"/><path d="M0 16.5H640M0 100H640M0 183.5H640M0 267H640M0 350.5H640M0 434H640M0 517.5H640M0 601H640M67 0V640M150.5 0V640M234 0V640M317.5 0V640M401 0V640M484.5 0V640M568 0V640" stroke="#1b2531" stroke-width="2" clip-path="url(#pa-tile)"/><circle cx="342" cy="67" r="42" fill="url(#pa-glow)"/><g fill="none" stroke="#4ee7a6" stroke-linecap="round" stroke-linejoin="round"><path d="M326 122V76" stroke-width="12"/><rect x="129.5" y="139" width="391.5" height="371" rx="72" fill="#16252c" stroke-opacity=".35" stroke-width="34"/><rect x="129.5" y="139" width="391.5" height="371" rx="72" stroke-width="13"/><rect x="80.5" y="322" width="37" height="94" rx="9" stroke-width="12" stroke="#58d6a7"/><rect x="532.5" y="322" width="37" height="94" rx="9" stroke-width="12" stroke="#58d6a7"/><rect x="187.5" y="226.5" width="275" height="196" rx="28" fill="#081410" stroke-width="11" stroke="#3fe2a3"/><path d="M228 374 283 323 325 354 425 262M383 262H425V304" stroke-width="16" stroke="#5bedaf"/><path d="M248 471H404" stroke-width="12" stroke-dasharray="19 15.25" stroke-opacity=".55"/></g><g fill="#4ee7a6"><circle cx="342" cy="67" r="16" fill="#70e2ae"/><circle cx="178" cy="187" r="11.5"/><circle cx="473" cy="187" r="11.5"/><circle cx="178" cy="462" r="11.5"/><circle cx="473" cy="462" r="11.5"/><circle cx="228" cy="374" r="13.5" fill="#5bedaf"/><circle cx="283" cy="323" r="13.5" fill="#5bedaf"/><circle cx="325" cy="354" r="13.5" fill="#5bedaf"/></g></svg></div>
				  <div>
				   <div class="kicker">Scalable Portfolio Agent</div>
				   <h1>Briefs &amp; reports</h1>
				   <p class="dateline">""" + count + newest + """
				</p>
				  </div>
				 </div>
				</header>
				""";
	}

	/**
	 * The newest of each kind, as three buttons.
	 *
	 * <p>What the page is opened for most of the time is today's brief, and finding it in a list
	 * of sixty is work a phone should not ask for.
	 */
	private String latest(List<Row> rows) {
		StringBuilder cards = new StringBuilder();
		for (ReportArchiveService.Kind kind : ORDER) {
			rows.stream().filter(row -> row.kind() == kind).findFirst().ifPresent(row ->
					cards.append("""
							  <a class="jump jump-""").append(row.slug()).append("\" href=\"")
							.append(escape(row.href())).append("\">")
							.append("<span class=\"jump-l\">").append(escape(row.label()))
							.append("</span><span class=\"jump-d\">").append(dateText(row))
							.append("</span></a>\n"));
		}
		return cards.isEmpty() ? "" : "<nav class=\"jumps wrap\">\n" + cards + "</nav>\n";
	}

	/**
	 * Search and the kind chips.
	 *
	 * <p>Marked {@code js-only}: they hide nothing without script, and a control that cannot work
	 * must not be shown working.
	 */
	private String controls(List<Row> rows) {
		StringBuilder chips = new StringBuilder();
		chips.append(chip("all", "All", rows.size()));
		for (ReportArchiveService.Kind kind : ORDER) {
			List<Row> of = rows.stream().filter(row -> row.kind() == kind).toList();
			if (!of.isEmpty()) {
				chips.append(chip(of.getFirst().slug(), of.getFirst().label(), of.size()));
			}
		}
		return """
				<div class="bar js-only">
				 <div class="wrap">
				  <label class="search">
				   <span class="sr">Filter</span>
				   <input id="q" type="search" inputmode="search" autocomplete="off"
				          placeholder="Filter by date or kind…">
				  </label>
				  <div class="chips" id="chips">
				""" + chips + """
				  </div>
				 </div>
				</div>
				""";
	}

	private static String chip(String slug, String label, int count) {
		return "   <button type=\"button\" class=\"chip\" data-kind=\"" + slug + "\">"
				+ escape(label)
				+ "<span class=\"n\">" + count + "</span>"
				+ "</button>\n";
	}

	private String reportList(List<Row> rows) {
		StringBuilder items = new StringBuilder();
		int index = 0;
		for (Row row : rows) {
			String date = dateText(row);
			String time = TIME.format(row.modified().atZone(this.zone));
			// Past the first page a row is sent hidden, so the list does not draw long and then shrink
			// as the script runs; without the script the stylesheet shows it again.
			items.append("  <li class=\"row\"").append(index++ < PER_PAGE ? "" : " hidden")
					.append(" data-kind=\"").append(row.slug())
					.append("\" data-text=\"")
					.append(escape((date + " " + row.label() + " " + stem(row.name()))
							.toLowerCase(Locale.ENGLISH)))
					.append("\">\n   <a href=\"").append(escape(row.href())).append("\">")
					.append("<span class=\"tag tag-").append(row.slug()).append("\">")
					.append(escape(row.label())).append("</span>")
					.append("<span class=\"when\">").append(date).append("</span>")
					.append("<span class=\"at\">").append(escape(time)).append("</span>")
					.append("</a>\n  </li>\n");
		}
		String empty = rows.isEmpty()
				? "  <li class=\"dim\">None yet.</li>\n"
				: "";
		return """
				<section id="reports" class="wrap">
				 <ul class="rows" id="rows">
				""" + items + empty + """
				 </ul>
				 <p class="nomatch" id="nomatch" hidden>Nothing matches that filter.</p>
				 <nav class="pager js-only" id="pager" hidden>
				  <button type="button" class="page" id="older">Show older</button>
				  <span class="range" id="range"></span>
				 </nav>
				</section>
				""";
	}

	/** A rolling file names no date, so it shows the day it was last written. */
	private String dateText(Row row) {
		LocalDate day = Objects.isNull(row.date())
				? row.modified().atZone(this.zone).toLocalDate()
				: row.date();
		return escape(ROW_DATE.format(day) + " · " + ROW_DAY.format(day));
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

	/**
	 * The page's head, sharing the reports' own tokens so the archive and the documents in it read
	 * as one system rather than as a list page bolted onto them.
	 *
	 * <p>{@code data-per-page} is a layout choice made against a phone's height, not a tunable.
	 */
	/** Rows a page opens with: the body's data-per-page, which the script reads, says the same. */
	private static final int PER_PAGE = 10;

	private static final String HEAD = """
			<!DOCTYPE html>
			<html lang="en"><head><meta charset="UTF-8">
			<meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover">
			<meta name="color-scheme" content="light dark">
			<title>Portfolio Briefs</title>
			<script>document.documentElement.className = "js";</script>
			<script>try { var theme = localStorage.getItem("theme"); if (theme === "dark" || theme === "light") { document.documentElement.setAttribute("data-theme", theme); } } catch (e) { }</script>
			<link rel="preconnect" href="https://fonts.googleapis.com">
			<link rel="stylesheet" href="https://fonts.googleapis.com/css2?family=Inter:wght@400;500;600;700&display=optional">
			<style>
			 :root { --ink:#0b1220; --ink2:#475569; --muted:#8a94a6; --line:#e6e8ee; --bg:#f4f5f8;
			         --card:#fff; --accent:#4f46e5; --chip:#eceef3;
			         --shadow:0 1px 2px rgba(15,23,42,.04), 0 4px 16px rgba(15,23,42,.06);
			         /* One hue per kind, spread round the wheel so no two read alike. */
			         --k-alerts:#dc2626; --k-market:#ea580c; --k-cashflow:#a16207; --k-pnl:#15803d;
			         --k-volume:#0e7490; --k-brief:#2563eb; --k-projection:#7c3aed;
			         --k-reaction:#be185d;
			         --text:Inter,-apple-system,'Segoe UI',Roboto,system-ui,sans-serif; }
			 :root[data-theme="light"] { color-scheme:light; }
			 :root[data-theme="dark"] { color-scheme:dark; }
			 /* The device's dark, unless this device chose light on Profile; and the chosen dark. */
			 @media (prefers-color-scheme: dark) {
			  :root:not([data-theme="light"]) { --ink:#eef1f6; --ink2:#a3adbd; --muted:#6b7587; --line:#232836; --bg:#0b0d12;
			          --card:#141821; --accent:#8b8cf8; --chip:#1c212c; --shadow:none;
			          --k-alerts:#f87171; --k-market:#fb923c; --k-cashflow:#facc15; --k-pnl:#4ade80;
			          --k-volume:#22d3ee; --k-brief:#60a5fa; --k-projection:#a78bfa;
			          --k-reaction:#f472b6; }
			 }
			 :root[data-theme="dark"] { --ink:#eef1f6; --ink2:#a3adbd; --muted:#6b7587; --line:#232836; --bg:#0b0d12;
			          --card:#141821; --accent:#8b8cf8; --chip:#1c212c; --shadow:none;
			          --k-alerts:#f87171; --k-market:#fb923c; --k-cashflow:#facc15; --k-pnl:#4ade80;
			          --k-volume:#22d3ee; --k-brief:#60a5fa; --k-projection:#a78bfa;
			          --k-reaction:#f472b6; }
			 * { box-sizing:border-box; }
			 html { touch-action:manipulation; }
			 body { margin:0; background:var(--bg); color:var(--ink); font:15px/1.5 var(--text);
			        font-feature-settings:"tnum" 1, "cv11" 1; -webkit-font-smoothing:antialiased;
			        -webkit-text-size-adjust:100%; }
			 .wrap { max-width:760px; margin:0 auto; padding:0 16px; }
			 .top { padding:24px 0 6px; }
			 .brand { display:flex; align-items:center; gap:12px; }
			 .mark { flex:none; width:40px; height:40px; }
			 .mark svg { display:block; width:100%; height:100%; }
			 .kicker { font-size:11px; font-weight:600; letter-spacing:.1em; text-transform:uppercase;
			           color:var(--muted); }
			 h1 { font-size:22px; margin:1px 0 1px; font-weight:700; letter-spacing:-.01em; }
			 .dateline, .dim, .nomatch { font-size:12.5px; color:var(--muted); margin:0; }
			 .sr { position:absolute; width:1px; height:1px; overflow:hidden; clip:rect(0 0 0 0); }
			 a { color:inherit; text-decoration:none; }

			 /* The newest of each kind, up top, in the order ORDER sets. The colour block sits beside
			    the name rather than above it, so a card is one line of reading and a phone shows all
			    seven without scrolling past them. */
			 .jumps { display:grid; gap:10px; grid-template-columns:repeat(auto-fill,minmax(170px,1fr));
			          margin:16px auto 4px; }
			 .jump { --k:var(--accent); display:grid; grid-template-columns:26px 1fr; column-gap:10px;
			         align-items:center; padding:11px 12px; border:1px solid var(--line);
			         border-radius:14px; background:var(--card);
			         box-shadow:var(--shadow); min-width:0; }
			 .jump::before { content:""; grid-row:1 / span 2; width:26px; height:26px; border-radius:8px;
			                 background:linear-gradient(135deg,var(--k),color-mix(in srgb,var(--k) 55%,#fff)); }
			 .jump:hover, .jump:active { border-color:var(--k); }
			 .jump-brief { --k:var(--k-brief); }
			 .jump-pnl { --k:var(--k-pnl); }
			 .jump-volume { --k:var(--k-volume); }
			 .jump-projection { --k:var(--k-projection); }
			 .jump-cashflow { --k:var(--k-cashflow); }
			 .jump-market { --k:var(--k-market); }
			 .jump-alerts { --k:var(--k-alerts); }
			 .jump-reaction { --k:var(--k-reaction); }
			 /* Two abreast on a phone, every card the same size, an odd last one included. */
			 @media (max-width:520px) {
			  .jumps { grid-template-columns:1fr 1fr; }
			 }
			 /* One line, sized so "Trading Volume" fits half a phone; a longer name ellipsises rather
			    than wrapping, which would make its row taller than its neighbours. */
			 .jump-l { grid-column:2; font-weight:600; font-size:14px; line-height:1.25;
			           white-space:nowrap; overflow:hidden; text-overflow:ellipsis; }
			 .jump-d { grid-column:2; font-size:12px; color:var(--muted); margin-top:1px;
			           white-space:nowrap; }

			 /* Sticky, because the list is long enough that the filter would otherwise be a scroll
			    back to the top. */
			 .bar { position:sticky; top:0; z-index:5; background:var(--bg); padding:12px 0 10px;
			        margin-top:18px; }
			 .search input { width:100%; font:16px/1.4 var(--text); color:var(--ink);
			                 background:var(--card); border:1px solid var(--line); border-radius:12px;
			                 padding:11px 14px; box-shadow:var(--shadow); }
			 .search input:focus { outline:2px solid var(--accent); outline-offset:-1px; }
			 .chips { display:flex; gap:7px; margin-top:10px; overflow-x:auto; padding-bottom:2px;
			          scrollbar-width:none; }
			 .chips::-webkit-scrollbar { display:none; }
			 .chip { flex:0 0 auto; font:600 12.5px/1 var(--text); color:var(--ink2); background:var(--chip);
			         border:1px solid transparent; border-radius:999px; padding:9px 13px;
			         cursor:pointer; white-space:nowrap; }
			 .chip .n { font-size:11px; font-weight:500; opacity:.65; margin-left:6px; }
			 .chip.on { background:var(--accent); border-color:var(--accent); color:#fff; }
			 .chip.on .n { opacity:.85; }

			 .rows { list-style:none; padding:0; margin:6px 0 0; background:var(--card);
			         border:1px solid var(--line); border-radius:16px; box-shadow:var(--shadow);
			         overflow:hidden; }
			 /* A filter that empties the list leaves no hollow card behind. */
			 .rows:not(:has(> li:not([hidden]))) { border:0; box-shadow:none; }
			 /* Each row draws the rule beneath it, and the last one's sits under the card's edge,
			    so hidden rows never leave a doubled or missing line. */
			 .rows > li { margin-bottom:-1px; }
			 .row a { display:flex; align-items:center; gap:10px; min-height:58px; padding:10px 16px;
			          border-bottom:1px solid var(--line); }
			 .row a:active { background:var(--chip); }
			 .dim { padding:16px; }
			 .when { font-size:13.5px; font-weight:500; margin-left:auto; white-space:nowrap; }
			 .at { font-size:12px; color:var(--muted); white-space:nowrap; min-width:38px;
			       text-align:right; }
			 .tag { --k:var(--muted); font-size:11px; font-weight:700; letter-spacing:.03em;
			        padding:4px 9px; border-radius:7px; white-space:nowrap; color:var(--k);
			        background:color-mix(in srgb,var(--k) 12%,transparent); }
			 .tag-brief { --k:var(--k-brief); }
			 .tag-pnl { --k:var(--k-pnl); }
			 .tag-volume { --k:var(--k-volume); }
			 .tag-projection { --k:var(--k-projection); }
			 .tag-cashflow { --k:var(--k-cashflow); }
			 .tag-market { --k:var(--k-market); }
			 .tag-alerts { --k:var(--k-alerts); }
			 .tag-reaction { --k:var(--k-reaction); }

			 .pager { display:flex; align-items:center; justify-content:center; gap:12px;
			          margin:16px 0 4px; }
			 .page { min-height:44px; padding:0 18px; font:600 13px/1 var(--text); color:var(--ink);
			         background:var(--card); border:1px solid var(--line); border-radius:12px;
			         cursor:pointer; box-shadow:var(--shadow); }
			 .range { font-size:12px; color:var(--muted); }
			 .nomatch { padding:14px 4px 0; }

			 .foot { margin:40px auto 0; padding:14px 16px 40px; border-top:1px solid var(--line);
			         font-size:11.5px; color:var(--muted); }
			 html:not(.js) .js-only, [hidden] { display:none !important; }
			 html:not(.js) li.row[hidden] { display:list-item !important; }
			 @view-transition { navigation: auto; }
			 ::view-transition-old(root), ::view-transition-new(root) { animation-duration:.18s; }
			</style></head>
			<body data-per-page="10">
			""";

	/**
	 * Filtering and paging, over rows that are all present in the markup.
	 *
	 * <p>Written in the same plain ES5 the reports' own fragments use: these files have to keep
	 * working opened straight off disk, with no build step and no network behind them.
	 */
	private static final String FOOT = """
			<footer class="foot wrap">
			 Mechanical threshold rules, not investment advice. Every figure here came from the
			 agent's own tools.
			</footer>
			<script>
			/*<![CDATA[*/
			(function () {
				var step = parseInt(document.body.getAttribute("data-per-page"), 10) || 10;
				var rows = [].slice.call(document.querySelectorAll("#rows > li.row"));
				var chips = [].slice.call(document.querySelectorAll("#chips .chip"));
				var pager = document.getElementById("pager");
				var range = document.getElementById("range");
				var older = document.getElementById("older");
				var nomatch = document.getElementById("nomatch");
				var search = document.getElementById("q");
				var kind = "all";
				// The list opens short and grows on request: a phone wants the latest few, and
				// the rest is one tap away rather than a page flip.
				var shown = step;
				// The kind, search and length a reader left, kept for this session: the index is
				// rewritten with every report, and the console reloads it when it is.
				var kept = {};
				try { kept = JSON.parse(sessionStorage.getItem("view:index")) || {}; } catch (e) { kept = {}; }
				function keepView() {
					try {
						sessionStorage.setItem("view:index",
								JSON.stringify({ kind: kind, q: search.value, shown: shown }));
					} catch (e) { /* storage off */ }
				}

				function text(el) { return el.getAttribute("data-text") || ""; }

				function matches(el, query, wanted) {
					if (wanted && wanted !== "all" && el.getAttribute("data-kind") !== wanted) {
						return false;
					}
					return !query || text(el).indexOf(query) >= 0;
				}

				function draw() {
					var query = search.value.trim().toLowerCase();

					var keep = rows.filter(function (row) {
						return matches(row, query, kind);
					});
					rows.forEach(function (row) { row.hidden = true; });
					keep.slice(0, shown).forEach(function (row) { row.hidden = false; });

					nomatch.hidden = keep.length > 0 || rows.length === 0;
					pager.hidden = keep.length <= shown;
					range.textContent = Math.min(shown, keep.length) + " of " + keep.length;
					keepView();
				}

				function reset() { shown = step; draw(); }

				chips.forEach(function (chip) {
					chip.addEventListener("click", function () {
						chips.forEach(function (other) { other.classList.remove("on"); });
						chip.classList.add("on");
						kind = chip.getAttribute("data-kind");
						reset();
						window.scrollTo(0, 0);
					});
				});
				search.addEventListener("input", reset);
				older.addEventListener("click", function () { shown += step; draw(); });

				var chosen = chips.filter(function (chip) {
					return chip.getAttribute("data-kind") === kept.kind;
				})[0] || chips[0];
				if (chosen) {
					chosen.classList.add("on");
					kind = chosen.getAttribute("data-kind");
				}
				search.value = kept.q || "";
				shown = kept.shown > step ? kept.shown : step;
				draw();
			})();
			/*]]>*/
			</script>
			</body></html>
			""";
}
