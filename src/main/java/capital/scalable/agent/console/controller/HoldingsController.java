package capital.scalable.agent.console.controller;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;

import capital.scalable.agent.engine.model.Holding;
import capital.scalable.agent.holdings.model.FollowedInstrument;
import capital.scalable.agent.holdings.model.ReportDate;
import capital.scalable.agent.holdings.service.HoldingsBrowserService;
import capital.scalable.agent.portfolio.model.PriceBar;

/**
 * The instruments with stored prices, tagged holding or watch, and for one of them its daily price
 * history and its last and next report dates. Read-only, from the database alone.
 */
@Controller
public class HoldingsController {

	private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd MMM yyyy", Locale.ENGLISH);

	private static final DateTimeFormatter SHORT = DateTimeFormatter.ofPattern("dd MMM", Locale.ENGLISH);

	/** One instrument as the list shows it: stored strings, nothing computed by the page. */
	public record Instrument(String isin, String name, String symbol, String tag, String tagClass,
			String price, String priceDay, String gain, String gainPercent, String gainClass,
			String gainSortValue, String gainPercentSortValue) {
	}

	/** The whole list, newest prices as the stores hold them, and when the broker was last read. */
	public record Listing(List<Instrument> instruments, String synced) {
	}

	/** One report date, its figures formatted; empty strings where nothing is stored. */
	public record Report(String date, String when, String eps, String status) {
	}

	/** A report day marked on the chart; a figure is empty where none is stored. */
	public record ReportDay(String date, String estimate, String actual, String currency, String result) {
	}

	private static final DateTimeFormatter MINUTE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

	private final HoldingsBrowserService holdings;

	private final ZoneId zone;

	private final Clock clock;

	public HoldingsController(HoldingsBrowserService holdings, ZoneId localZone, Clock clock) {
		this.holdings = holdings;
		this.zone = localZone;
		this.clock = clock;
	}

	/** The earlier address of the page, which is in the app now; {@code ?isin=} still opens that instrument. */
	@GetMapping("/console/holdings")
	String page(HttpServletRequest request) {
		return AppController.moved(request, "holdings");
	}

	/** Every followed instrument with its last stored price and its gain; the page filters and sorts. */
	@GetMapping("/console/api/holdings")
	@ResponseBody
	Listing list() {
		List<FollowedInstrument> all = this.holdings.list();
		Map<String, HoldingsBrowserService.Latest> latest = this.holdings.latest();
		Map<String, Holding> held = this.holdings.positions();
		LocalDate today = LocalDate.now(this.clock.withZone(this.zone));
		List<Instrument> instruments = all.stream()
				.map(each -> {
					HoldingsBrowserService.Latest price = latest.get(each.isin());
					String[] gain = gain(held.get(each.isin()));
					return new Instrument(each.isin(), each.name(), Objects.requireNonNullElse(each.symbol(), ""),
							each.tag().label(), each.tag().name().toLowerCase(Locale.ROOT),
							Objects.isNull(price) ? "" : plain(price.price())
									+ (Objects.isNull(price.currency()) ? "" : " " + price.currency()),
							Objects.isNull(price) ? "" : price.date().equals(today) ? "Today" : SHORT.format(price.date()),
							gain[0], gain[1], gain[2], gain[3], gain[4]);
				})
				.toList();
		return new Listing(instruments, Objects.toString(this.holdings.lastSynced(), ""));
	}

	/**
	 * Gain or loss on the open position as the broker's cost and the last cycle's price give it:
	 * amount, percent and a class, then the same two figures unrounded for the list's sort; all
	 * empty when the broker gave no cost or no price.
	 */
	private static String[] gain(Holding held) {
		String[] none = { "", "", "", "", "" };
		if (Objects.isNull(held)) {
			return none;
		}
		BigDecimal change = held.unrealizedAbsolute();
		BigDecimal percent = held.unrealizedPercent();
		if (Objects.isNull(change) || Objects.isNull(percent)) {
			return none;
		}
		String sign = change.signum() > 0 ? "+" : change.signum() < 0 ? "−" : "";
		String money = change.abs().setScale(2, RoundingMode.HALF_UP).toPlainString();
		String currency = Objects.requireNonNullElse(held.currency(), "");
		String shown = switch (currency) {
			case "EUR" -> sign + "€" + money;
			case "USD" -> sign + "$" + money;
			case "GBP" -> sign + "£" + money;
			default -> sign + money + (currency.isEmpty() ? "" : " " + currency);
		};
		return new String[] { shown, sign + percent.abs().setScale(2, RoundingMode.HALF_UP).toPlainString() + "%",
				change.signum() > 0 ? "up" : change.signum() < 0 ? "down" : "flat", change.toPlainString(),
				percent.toPlainString() };
	}

	/** One instrument's popup, as the page draws it, every figure ready to show. */
	public record Detail(String name, String isin, String symbol, String tag, String tagClass, String currency,
			List<List<String>> bars, List<ReportDay> reportDays, boolean reports, Report last, Report next) {
	}

	@GetMapping("/console/api/holdings/{isin}")
	@ResponseBody
	ResponseEntity<Detail> detail(@PathVariable String isin) {
		Optional<FollowedInstrument> found = this.holdings.find(isin.strip());
		if (found.isEmpty()) {
			return ResponseEntity.notFound().build();
		}
		FollowedInstrument instrument = found.get();
		LocalDate today = LocalDate.now(this.clock.withZone(this.zone));
		List<PriceBar> bars = this.holdings.history(instrument.isin(), today);
		List<List<String>> rows = new ArrayList<>();
		for (PriceBar bar : bars) {
			rows.add(List.of(bar.date().toString(), plain(bar.open()), plain(bar.high()), plain(bar.low()),
					plain(bar.close()), note(bar)));
		}
		List<ReportDay> reportDays = bars.isEmpty() ? List.of()
				: this.holdings.reportDates(instrument.isin(), bars.get(0).date(), today.plusYears(1)).stream()
						.map(HoldingsController::reportDay).toList();
		return ResponseEntity.ok(new Detail(instrument.name(), instrument.isin(),
				Objects.requireNonNullElse(instrument.symbol(), ""), instrument.tag().label(),
				instrument.tag().name().toLowerCase(Locale.ROOT),
				bars.isEmpty() ? "" : Objects.requireNonNullElse(bars.get(bars.size() - 1).currency(), ""),
				rows,
				reportDays, this.holdings.reportsEarnings(instrument.isin()),
				this.holdings.lastReport(instrument.isin(), today).map(date -> report(date, today)).orElse(null),
				this.holdings.nextReport(instrument.isin(), today).map(date -> report(date, today)).orElse(null)));
	}

	/** The short charts: a price each cycle over a day, every five minutes over a week, hourly over a month. */
	@GetMapping("/console/api/holdings/{isin}/ticks")
	@ResponseBody
	ResponseEntity<List<List<String>>> ticks(@PathVariable String isin,
			@RequestParam(defaultValue = "DAY") HoldingsBrowserService.Span span) {
		return this.holdings.find(isin.strip()).map(instrument -> ResponseEntity.ok(this.holdings
				.ticks(instrument.isin(), span).stream()
				.map(tick -> List.of(MINUTE.format(tick.at().atZone(this.zone)), plain(tick.price()))).toList()))
				.orElseGet(() -> ResponseEntity.notFound().build());
	}

	/**
	 * A logo a report already collected. The CDN's file is not trusted to be inert, so it is served
	 * with a policy that lets it draw and nothing else.
	 */
	@GetMapping("/console/holdings/logo")
	@ResponseBody
	ResponseEntity<byte[]> logo(@RequestParam String isin) {
		return this.holdings.logo(isin).map(logo -> ResponseEntity.ok()
				.contentType(MediaType.parseMediaType(logo.mime()))
				.cacheControl(CacheControl.maxAge(1, TimeUnit.DAYS).cachePrivate())
				.header("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'; sandbox")
				.header("X-Content-Type-Options", "nosniff")
				.body(logo.bytes()))
				// Not an error: the page draws the name's first letter, and asks again in an hour.
				.orElseGet(() -> ResponseEntity.noContent()
						.cacheControl(CacheControl.maxAge(1, TimeUnit.HOURS).cachePrivate()).build());
	}

	/** Every word of the search in the name, ISIN or symbol, as the page's own filter reads it. */
	private static boolean matches(FollowedInstrument instrument, String needle) {
		String haystack = (instrument.name() + " " + instrument.isin() + " "
				+ Objects.requireNonNullElse(instrument.symbol(), "")).toLowerCase(Locale.ROOT);
		for (String word : needle.split("\\s+")) {
			if (!word.isEmpty() && !haystack.contains(word)) {
				return false;
			}
		}
		return true;
	}

	/** What the day's row carries beyond its prices: how it was stored, and a suspected split. */
	private static String note(PriceBar bar) {
		if (bar.isSuspectedSplit()) {
			return "split?";
		}
		return bar.isSeeded() ? "close only" : "";
	}

	private static ReportDay reportDay(ReportDate date) {
		String result = "";
		if (Objects.nonNull(date.epsEstimate()) && Objects.nonNull(date.epsActual())) {
			int against = date.epsActual().compareTo(date.epsEstimate());
			result = against > 0 ? "up" : against < 0 ? "down" : "";
		}
		return new ReportDay(date.date().toString(), plain(date.epsEstimate()), plain(date.epsActual()),
				Objects.requireNonNullElse(date.epsCurrency(), ""), result);
	}

	private static Report report(ReportDate date, LocalDate today) {
		String when = switch (date.time()) {
			case BEFORE_OPEN -> "before the open";
			case DURING_MARKET -> "during the session";
			case AFTER_CLOSE -> "after the close";
			case UNKNOWN -> "";
		};
		String currency = Objects.requireNonNullElse(date.epsCurrency(), "");
		String eps = Objects.isNull(date.epsEstimate()) && Objects.isNull(date.epsActual()) ? ""
				: (Objects.isNull(date.epsEstimate()) ? "" : "EPS estimate " + plain(date.epsEstimate()))
				+ (Objects.nonNull(date.epsEstimate()) && Objects.nonNull(date.epsActual()) ? " · " : "")
				+ (Objects.isNull(date.epsActual()) ? "" : "actual " + plain(date.epsActual()))
				+ (currency.isEmpty() ? "" : " " + currency);
		return new Report(DAY.format(date.date()), when, eps.strip(), date.reported() ? "Reported"
				: date.date().isBefore(today) ? "No actual figure stored" : "Scheduled");
	}

	/** A price as stored, trailing zeros trimmed but never fewer than two decimals; empty when absent. */
	private static String plain(BigDecimal value) {
		if (Objects.isNull(value)) {
			return "";
		}
		BigDecimal trimmed = value.stripTrailingZeros();
		return (trimmed.scale() < 2 ? trimmed.setScale(2) : trimmed).toPlainString();
	}
}
