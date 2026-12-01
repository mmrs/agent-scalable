package capital.scalable.agent.console.controller;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

import capital.scalable.agent.transactions.model.TransactionRow;
import capital.scalable.agent.transactions.service.SaleGainService;
import capital.scalable.agent.transactions.service.SaleGainService.Gain;
import capital.scalable.agent.transactions.service.TransactionBrowserService;
import capital.scalable.agent.transactions.service.TransactionBrowserService.Filter;
import capital.scalable.agent.transactions.service.TransactionBrowserService.Found;

/**
 * Every stored transaction, newest first, with filters by kind, money in or out, name or ISIN, and
 * dates. Read-only, and from the database alone: nothing here reaches the broker.
 */
@Controller
public class TransactionsController {

	private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT);

	private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("EEEE, dd.MM.yyyy",
			Locale.ENGLISH);

	/** Rows per page. */
	private static final int PAGE = 25;

	/** The broker's kinds in plain words, with an icon; any other kind shows as the broker spells it. */
	private static final Map<String, String[]> KINDS = Map.of(
			"BUY", new String[] { "📈", "Buy" },
			"SELL", new String[] { "💰", "Sell" },
			"DEPOSIT", new String[] { "📥", "Deposit" },
			"WITHDRAWAL", new String[] { "📤", "Withdrawal" },
			"DISTRIBUTION", new String[] { "💵", "Dividend" },
			"INTEREST", new String[] { "🏦", "Interest" },
			"TAX", new String[] { "🧾", "Tax" },
			"TAX_RETURN", new String[] { "↩️", "Tax refund" });

	/** One row as the page shows it, its figures formatted; only a sale's gain is worked out. */
	public record Row(String time, String icon, String kind, String name, String isin, String quantity,
			String amount, boolean credit, String tax, String taxParts, String fee, String gross,
			String status, boolean cancelled, String gain, String gainPercent, String gainBeforeTax,
			boolean gainUp, String gainNote) {
	}

	/** The rows of one calendar day, under its heading. */
	public record Day(String label, List<Row> rows) {
	}

	private final TransactionBrowserService transactions;

	private final SaleGainService gains;

	private final ZoneId zone;

	private final Clock clock;

	public TransactionsController(TransactionBrowserService transactions, SaleGainService gains,
			ZoneId localZone, Clock clock) {
		this.transactions = transactions;
		this.gains = gains;
		this.zone = localZone;
		this.clock = clock;
	}

	@GetMapping("/console/transactions")
	String transactions(@RequestParam(defaultValue = "") String kind,
			@RequestParam(defaultValue = "") String flow, @RequestParam(defaultValue = "") String q,
			@RequestParam(defaultValue = "") String from, @RequestParam(defaultValue = "") String to,
			@RequestParam(defaultValue = "0") int page, Model model) {
		List<String> kinds = this.transactions.kinds();
		String chosenKind = kinds.contains(kind) ? kind : "";
		String chosenFlow = List.of("credit", "debit").contains(flow) ? flow : "";
		String search = q.strip().length() > 60 ? q.strip().substring(0, 60) : q.strip();
		LocalDate fromDate = date(from);
		LocalDate toDate = date(to);
		Filter filter = new Filter(chosenKind, chosenFlow, search, fromDate, toDate);

		Found found = this.transactions.find(filter, this.zone, page, PAGE);
		int pages = (int) Math.max(1, (found.total() + PAGE - 1) / PAGE);
		int at = found.page();

		model.addAttribute("days", days(found.rows(), gainsOf(found.rows())));
		model.addAttribute("kinds", kinds.stream().map(each -> Map.of("value", each,
				"label", icon(each) + " " + label(each))).toList());
		model.addAttribute("kind", chosenKind);
		model.addAttribute("flow", chosenFlow);
		model.addAttribute("q", search);
		model.addAttribute("from", Objects.isNull(fromDate) ? "" : fromDate.toString());
		model.addAttribute("to", Objects.isNull(toDate) ? "" : toDate.toString());
		model.addAttribute("filtered", !chosenKind.isEmpty() || !chosenFlow.isEmpty() || !search.isEmpty()
				|| Objects.nonNull(fromDate) || Objects.nonNull(toDate));
		model.addAttribute("page", at);
		model.addAttribute("pages", pages);
		model.addAttribute("pageNumbers", ActivityController.pageNumbers(at, pages));
		model.addAttribute("total", found.total());
		model.addAttribute("shownFrom", found.rows().isEmpty() ? 0 : (long) at * PAGE + 1);
		model.addAttribute("shownTo", (long) at * PAGE + found.rows().size());
		model.addAttribute("zone", this.zone.getId());
		Instant synced = this.transactions.lastSynced();
		model.addAttribute("synced", Objects.isNull(synced) ? "" : synced.toString());
		return "console/transactions";
	}

	private static LocalDate date(String text) {
		try {
			return text.isBlank() ? null : LocalDate.parse(text.strip());
		}
		catch (DateTimeParseException ex) {
			return null;
		}
	}

	/** The gain of each sale on this page that its stored purchases cover in full. */
	private Map<String, Gain> gainsOf(List<TransactionRow> rows) {
		return this.gains.forSales(rows.stream()
				.filter(row -> "SELL".equals(row.kind()) && !row.cancelled())
				.map(TransactionRow::id).toList());
	}

	private List<Day> days(List<TransactionRow> rows, Map<String, Gain> gains) {
		LocalDate today = LocalDate.now(this.clock.withZone(this.zone));
		Map<LocalDate, List<Row>> byDay = new LinkedHashMap<>();
		for (TransactionRow row : rows) {
			LocalDate day = Objects.isNull(row.occurredAt()) ? LocalDate.MIN
					: row.occurredAt().atZone(this.zone).toLocalDate();
			byDay.computeIfAbsent(day, ignored -> new ArrayList<>()).add(view(row, gains.get(row.id())));
		}
		return byDay.entrySet().stream().map(day -> new Day(
				day.getKey().equals(LocalDate.MIN) ? "Undated"
						: day.getKey().equals(today) ? "Today"
						: day.getKey().equals(today.minusDays(1)) ? "Yesterday" : DAY.format(day.getKey()),
				day.getValue())).toList();
	}

	private Row view(TransactionRow row, Gain gain) {
		String currency = Objects.requireNonNullElse(row.currency(), "EUR");
		boolean credit = Objects.nonNull(row.amount()) && row.amount().signum() > 0;
		return new Row(Objects.isNull(row.occurredAt()) ? "" : TIME.format(row.occurredAt().atZone(this.zone)),
				icon(row.kind()), label(row.kind()), Objects.requireNonNullElse(row.name(), ""),
				Objects.requireNonNullElse(row.isin(), ""),
				Objects.isNull(row.quantity()) || row.quantity().signum() == 0 ? ""
						: row.quantity().stripTrailingZeros().toPlainString(),
				money(row.amount(), currency, true), credit, money(row.tax(), currency, false),
				taxParts(row, currency), money(row.fee(), currency, false),
				money(row.gross(), currency, false), row.status(), row.cancelled(),
				Objects.isNull(gain) ? "" : money(gain.gain(), currency, true),
				Objects.isNull(gain) || Objects.isNull(gain.percent()) ? ""
						: (gain.percent().signum() > 0 ? "+" : "") + gain.percent().toPlainString() + " %",
				Objects.isNull(gain) || Objects.isNull(gain.beforeTax()) ? ""
						: money(gain.beforeTax(), currency, true),
				Objects.nonNull(gain) && gain.gain().signum() >= 0, gainNote(gain));
	}

	/** Says which units a part-matched sale's gain covers; empty when the purchases cover it all. */
	private static String gainNote(Gain gain) {
		if (Objects.isNull(gain) || gain.matched().compareTo(gain.sold()) >= 0) {
			return "";
		}
		return "On " + gain.matched().stripTrailingZeros().toPlainString() + " of "
				+ gain.sold().stripTrailingZeros().toPlainString()
				+ " units — no purchase on record for the rest";
	}

	/** A trade's tax as the broker itemised it, the zero parts left out; empty when not itemised. */
	private static String taxParts(TransactionRow row, String currency) {
		List<String> parts = new ArrayList<>();
		addPart(parts, "KapESt", row.capitalGainsTax(), currency);
		addPart(parts, "Soli", row.solidarityTax(), currency);
		addPart(parts, "Church", row.churchTax(), currency);
		return String.join(" · ", parts);
	}

	private static void addPart(List<String> parts, String label, BigDecimal value, String currency) {
		if (Objects.nonNull(value) && value.signum() != 0) {
			parts.add(label + " " + money(value, currency, false));
		}
	}

	static String icon(String kind) {
		return KINDS.containsKey(kind) ? KINDS.get(kind)[0] : "📄";
	}

	static String label(String kind) {
		if (KINDS.containsKey(kind)) {
			return KINDS.get(kind)[1];
		}
		String words = Objects.toString(kind, "Other").replace('_', ' ').toLowerCase(Locale.ROOT);
		return words.isEmpty() ? "Other" : Character.toUpperCase(words.charAt(0)) + words.substring(1);
	}

	/** A stored figure as written, in German grouping, signed where asked; empty when not stored. */
	static String money(BigDecimal value, String currency, boolean signed) {
		if (Objects.isNull(value)) {
			return "";
		}
		DecimalFormat format = new DecimalFormat("#,##0.00", DecimalFormatSymbols.getInstance(Locale.GERMANY));
		String text = format.format(value.abs().setScale(2, RoundingMode.HALF_UP));
		String sign = !signed ? "" : value.signum() > 0 ? "+" : value.signum() < 0 ? "−" : "";
		return sign + text + " " + ("EUR".equals(currency) ? "€" : currency);
	}
}
