package capital.scalable.agent.reports.model;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.temporal.IsoFields;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;

import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.engine.service.RealizedLedgerService;
import capital.scalable.agent.income.repository.IncomeHistoryRepository;

/**
 * Realized profit and loss, ready to render.
 *
 * <p>Aggregation happens here rather than in the template, so the same figures can be asserted on
 * directly. Unmatched sales are carried through prominently: a total that quietly excludes sales
 * with no cost basis reads as complete when it is not.
 *
 * @param unmatched sales no purchase in the available history accounts for — never given an
 *     invented basis, and never folded into the total
 */
public record PnlReport(
		LocalDate date,
		LocalTime generatedAt,
		String currency,
		SessionMode sessionMode,
		String agentMode,
		List<RealizedLedgerService.Sale> sales,
		List<RealizedLedgerService.Unmatched> unmatched,
		BigDecimal total,

		/**
		 * Income, kept beside the realized figures and never inside them. A dividend is not a
		 * capital gain, and one total spanning both matches nothing the broker or a tax form
		 * states — so nothing above this line is computed from it.
		 */
		List<IncomeHistoryRepository.StoredIncome> income,

		/** Broker reads this report cost, stated so the figure above can be judged. */
		long brokerCalls,

		/**
		 * Trades the ledger was never handed, because their currency is not this report's.
		 *
		 * <p>Carried rather than derived: by the time a sale reaches this page it has already been
		 * FIFO-matched, so the excluded ones are not here to be counted.
		 */
		long foreignCurrencyTrades) {

	public PnlReport {
		sales = List.copyOf(sales);
		unmatched = List.copyOf(unmatched);
		income = List.copyOf(income);
	}

	/**
	 * Without a stated exclusion count, which means none — the ledger was handed everything.
	 *
	 * <p>Zero rather than unknown: a report that cannot say what it left out left out nothing.
	 */
	public PnlReport(LocalDate date, LocalTime generatedAt, String currency,
			SessionMode sessionMode, String agentMode, List<RealizedLedgerService.Sale> sales,
			List<RealizedLedgerService.Unmatched> unmatched, BigDecimal total,
			List<IncomeHistoryRepository.StoredIncome> income, long brokerCalls) {
		this(date, generatedAt, currency, sessionMode, agentMode, sales, unmatched, total, income,
				brokerCalls, 0);
	}

	/** Without a generation time — the dateline then carries the counts and omits the hour. */
	public PnlReport(LocalDate date, String currency, SessionMode sessionMode, String agentMode,
			List<RealizedLedgerService.Sale> sales, List<RealizedLedgerService.Unmatched> unmatched,
			BigDecimal total) {
		this(date, null, currency, sessionMode, agentMode, sales, unmatched, total, List.of(), 0, 0);
	}

	public static PnlReport from(LocalDate date, LocalTime generatedAt,
			SessionMode sessionMode, String agentMode, RealizedLedgerService.Report report,
			long brokerCalls) {
		return from(date, generatedAt, sessionMode, agentMode, report, List.of(), brokerCalls, 0);
	}

	/** The same, with the income the report reads beside the ledger it reads. */
	public static PnlReport from(LocalDate date, LocalTime generatedAt,
			SessionMode sessionMode, String agentMode, RealizedLedgerService.Report report,
			List<IncomeHistoryRepository.StoredIncome> income, long brokerCalls) {
		return from(date, generatedAt, sessionMode, agentMode, report, income, brokerCalls, 0);
	}

	/** The same, stating how many trades were left out of the ledger as foreign currency. */
	public static PnlReport from(LocalDate date, LocalTime generatedAt,
			SessionMode sessionMode, String agentMode, RealizedLedgerService.Report report,
			List<IncomeHistoryRepository.StoredIncome> income, long brokerCalls,
			long foreignCurrencyTrades) {
		return new PnlReport(date, generatedAt, report.currency(), sessionMode, agentMode,
				report.sales(), report.unmatched(), report.total(), income, brokerCalls,
				foreignCurrencyTrades);
	}

	/**
	 * What this file is and when it was made, in the portfolio brief's own wording.
	 *
	 * <p>The counts are here because the headline total cannot be checked without them: a figure
	 * over 672 sales and a figure over 16 are different claims, and the second one silently
	 * understates. Unmatched sales are named for the same reason they are named in the body.
	 */
	public String dateline() {
		String when = Objects.isNull(this.generatedAt) ? ""
				: "generated %02d:%02d · ".formatted(this.generatedAt.getHour(),
						this.generatedAt.getMinute());
		// Stated for the same reason the brief states its own: a figure whose price is hidden cannot
		// be judged. Small now that the history comes from the sync's cache rather than a paging of
		// the whole account — and with caching off the count is the paging, which is the point.
		String cost = this.brokerCalls <= 0 ? "" : "%d CLI calls · ".formatted(this.brokerCalls);
		String line = when + cost + "%d sale(s)".formatted(this.sales.size());
		if (!this.unmatched.isEmpty()) {
			line += " · %d without a matching purchase".formatted(this.unmatched.size());
		}
		if (this.income.isEmpty()) {
			return line;
		}
		// Stated the way unmatched sales are, and for the same reason: a withheld total over 40
		// of 58 records is a different claim from one over all 58, and the figure alone cannot
		// say which it is.
		//
		// Counted the way the section counts, or the page carries two totals for one thing: the
		// tax bookings are not income and are named separately here too.
		String counted = incomeFullyCovered()
				? " · %d income record(s)".formatted(incomeRecords())
				: " · %d income record(s), %d of %d with the broker's figures"
						.formatted(incomeRecords(), enrichedIncome(), coverableIncome());
		return line + counted + (hasTaxBookings()
				? " · %d tax booking(s)".formatted(taxBookingRecords()) : "");
	}

	public String sessionBadge() {
		return this.sessionMode.label();
	}

	public boolean hasUnmatched() {
		return !this.unmatched.isEmpty();
	}

	public boolean hasSales() {
		return !this.sales.isEmpty();
	}

	/** Sales whose withheld tax is stored — the coverage the net figure below must state. */
	public long enrichedSales() {
		return this.sales.stream()
				.filter(sale -> Objects.nonNull(sale.tax())).count();
	}

	public boolean hasKnownTax() {
		return enrichedSales() > 0;
	}

	/** Stored withholding only, summed — never an estimate. */
	public BigDecimal knownTax() {
		return this.sales.stream().map(RealizedLedgerService.Sale::tax)
				.filter(Objects::nonNull)
				.reduce(BigDecimal.ZERO, BigDecimal::add);
	}

	/**
	 * The total before withholding — settled total plus stored tax. The settled total is
	 * already net: a settled amount is the cash that moved after the broker's deduction.
	 */
	public BigDecimal grossBeforeWithholding() {
		return this.total.add(knownTax());
	}

	/**
	 * The currency as a sign where one is known, and as its code where it is not.
	 *
	 * <p>Falling back to the code rather than to a guessed glyph: an unknown currency printed with
	 * the wrong sign is a figure that reads as a different amount of a different thing, which is
	 * worse than the three letters it replaced.
	 */
	public String currencySign() {
		return switch (Objects.isNull(this.currency) ? ""
				: this.currency.toUpperCase(Locale.ROOT)) {
			case "EUR" -> "€";
			case "USD" -> "$";
			case "GBP" -> "£";
			case "CHF" -> "CHF";
			default -> this.currency;
		};
	}

	// Two tables rather than one, because interest forces it: every interest record and every
	// tax refund carries no instrument at all, and a by-instrument table holding them would
	// either sort blank rows among real ones or drop them from a total labelled "income".

	public boolean hasIncome() {
		return !this.income.isEmpty();
	}

	/** Income records — what the account was paid. Tax movements are counted separately. */
	public int incomeRecords() {
		return (int) earned().count();
	}

	/** The standalone tax bookings: not income, and reported through the withheld figure. */
	public long taxBookingRecords() {
		return inReportCurrency().stream()
				.filter(stored -> stored.observed().kind().isTaxMovement()).count();
	}

	public boolean hasTaxBookings() {
		return taxBookingRecords() > 0;
	}

	/** What the account was actually paid, in the report's currency. */
	private java.util.stream.Stream<IncomeHistoryRepository.StoredIncome> earned() {
		return inReportCurrency().stream()
				.filter(stored -> !stored.observed().kind().isTaxMovement());
	}

	/**
	 * The tax the standalone bookings account for, as withholding.
	 *
	 * <p>Sign-flipped: cash leaving is tax taken, and a refund is negative withholding — the
	 * convention a losing sale's refund already follows in the realized tables.
	 *
	 * <p>Nothing is derived that the broker did not state: the kind is what says the amount
	 * is tax.
	 */
	public BigDecimal taxBookingWithheld() {
		return inReportCurrency().stream()
				.filter(stored -> stored.observed().kind().isTaxMovement())
				.map(stored -> zeroIfNull(stored.observed().amount()).negate())
				.reduce(BigDecimal.ZERO, BigDecimal::add);
	}

	/** How many carry the broker's figures — the coverage every gross and withheld total states. */
	public long enrichedIncome() {
		return this.income.stream().filter(IncomeHistoryRepository.StoredIncome::enriched).count();
	}

	/**
	 * Records a detail fetch could ever cover.
	 *
	 * <p>The standalone tax bookings are not among them: the broker itemises no gross for a record
	 * that is itself the tax. Counting them would leave coverage permanently short of complete and
	 * read as a fetch that keeps failing.
	 */
	public long coverableIncome() {
		return this.income.stream()
				.filter(stored -> stored.observed().kind().carriesWithholding()).count();
	}

	public boolean incomeFullyCovered() {
		return enrichedIncome() == coverableIncome();
	}

	/**
	 * Records in the report's own currency — the only ones any total below may add.
	 *
	 * <p>Every record observed on this account is EUR, but the broker states a currency per record
	 * and this page prints one sign. Adding dollars into a euro total is wrong by the exchange
	 * rate and says nothing about being mixed; converting invents a rate nobody supplied.
	 *
	 * <p>So a foreign record is counted and named, never summed.
	 */
	/**
	 * Recomputed per call — a record cannot cache it. O(records) each time and the section calls
	 * it about ten times per render, which at income's real size is nothing; a caller who finds
	 * this hot should hoist one call, not add a cache here.
	 */
	private List<IncomeHistoryRepository.StoredIncome> inReportCurrency() {
		return this.income.stream().filter(this::sameCurrency).toList();
	}

	private boolean sameCurrency(IncomeHistoryRepository.StoredIncome stored) {
		String held = stored.observed().currency();
		// A record with no currency stated is treated as the report's: the broker always states
		// one, so this is the fixture-shaped case, not a foreign payment in disguise.
		return Objects.isNull(held) || Objects.isNull(this.currency)
				|| held.equalsIgnoreCase(this.currency);
	}

	/** Income the totals leave out because it is in another currency. Normally zero. */
	public long foreignCurrencyIncome() {
		return this.income.size() - inReportCurrency().size();
	}

	public boolean hasForeignCurrencyIncome() {
		return foreignCurrencyIncome() > 0;
	}

	/**
	 * Trades the totals leave out because they are in another currency. Normally zero.
	 *
	 * <p>Counted before the FIFO matching rather than filtered out of it afterwards: a foreign sale
	 * paired against euro lots produces a plausible figure, and no later filter can unpick which
	 * lot it consumed. The ledger is handed only what it may total.
	 */
	public boolean hasForeignCurrencyTrades() {
		return this.foreignCurrencyTrades > 0;
	}

	/**
	 * What actually reached the account as income. Known for every record: the broker credits it.
	 *
	 * <p>Tax movements are excluded. A refund is cash arriving, but a total labelled income that
	 * includes one reconciles against nothing the broker calls income.
	 */
	public BigDecimal incomeNet() {
		return earned()
				.map(stored -> stored.observed().amount())
				.filter(Objects::nonNull)
				.reduce(BigDecimal.ZERO, BigDecimal::add);
	}

	/** Before withholding, over the enriched records only — never derived from the net. */
	public BigDecimal incomeGross() {
		return earned().map(IncomeHistoryRepository.StoredIncome::grossAmount)
				.filter(Objects::nonNull)
				.reduce(BigDecimal.ZERO, BigDecimal::add);
	}

	/**
	 * Everything the tax authority took on income: withheld from the payments themselves, plus
	 * whatever the standalone bookings charged or refunded. Refunds are negative.
	 */
	public BigDecimal incomeWithheld() {
		return earned().map(IncomeHistoryRepository.StoredIncome::taxAmount)
				.filter(Objects::nonNull)
				.reduce(BigDecimal.ZERO, BigDecimal::add)
				.add(taxBookingWithheld());
	}

	/**
	 * One instrument's income, largest net first.
	 *
	 * @param covered how many of this name's records carry the broker's figures — zero means the
	 *     gross and withheld columns are unknown, not none
	 */
	public record IncomeByInstrument(String isin, String name, BigDecimal net, BigDecimal gross,
			BigDecimal withheld, int records, int covered) {

		public boolean covers() {
			return this.covered > 0;
		}
	}

	/** The income the broker attributes to an instrument — dividends, and tax booked against one. */
	public List<IncomeByInstrument> incomeByInstrument() {
		Map<String, IncomeByInstrument> totals = new LinkedHashMap<>();
		for (IncomeHistoryRepository.StoredIncome stored : earned().toList()) {
			String isin = stored.observed().relatedIsin();
			if (Objects.isNull(isin)) {
				continue;
			}
			totals.merge(isin, rowFor(isin, stored), PnlReport::mergeInstrument);
		}
		List<IncomeByInstrument> out = new ArrayList<>(totals.values());
		out.sort(Comparator.comparing(IncomeByInstrument::net).reversed());
		return List.copyOf(out);
	}

	private static IncomeByInstrument rowFor(String isin,
			IncomeHistoryRepository.StoredIncome stored) {
		return new IncomeByInstrument(isin,
				textOr(stored.observed().name(), isin),
				zeroIfNull(stored.observed().amount()),
				zeroIfNull(stored.grossAmount()), zeroIfNull(stored.taxAmount()),
				1, stored.enriched() ? 1 : 0);
	}

	private static IncomeByInstrument mergeInstrument(IncomeByInstrument existing,
			IncomeByInstrument added) {
		return new IncomeByInstrument(existing.isin(), existing.name(),
				existing.net().add(added.net()), existing.gross().add(added.gross()),
				existing.withheld().add(added.withheld()),
				existing.records() + added.records(), existing.covered() + added.covered());
	}

	/**
	 * One kind's income where the broker names no instrument — interest, and tax bookings that
	 * stand alone.
	 */
	public record IncomeByKind(String kind, BigDecimal net, BigDecimal gross, BigDecimal withheld,
			int records, int covered) {

		public boolean covers() {
			return this.covered > 0;
		}
	}

	/** The other table: what has no instrument to be grouped under, grouped by kind instead. */
	public List<IncomeByKind> incomeWithoutInstrument() {
		Map<String, IncomeByKind> totals = new LinkedHashMap<>();
		for (IncomeHistoryRepository.StoredIncome stored : earned().toList()) {
			if (Objects.nonNull(stored.observed().relatedIsin())) {
				continue;
			}
			String kind = stored.observed().kind().name();
			totals.merge(kind, new IncomeByKind(kind, zeroIfNull(stored.observed().amount()),
							zeroIfNull(stored.grossAmount()), zeroIfNull(stored.taxAmount()),
							1, stored.enriched() ? 1 : 0),
					(existing, added) -> new IncomeByKind(existing.kind(),
							existing.net().add(added.net()), existing.gross().add(added.gross()),
							existing.withheld().add(added.withheld()),
							existing.records() + added.records(),
							existing.covered() + added.covered()));
		}
		// Largest first, as every other income table on the page: a reader comparing two of them
		// should not have to notice that one is ordered by name instead. Kind breaks a tie.
		List<IncomeByKind> out = new ArrayList<>(totals.values());
		out.sort(Comparator.comparing(IncomeByKind::net).reversed()
				.thenComparing(IncomeByKind::kind));
		return List.copyOf(out);
	}

	/**
	 * One year's standalone tax bookings of one kind, most recent first.
	 *
	 * <p>Not income, so they are not in the two tables above. They are here because the withheld
	 * column they feed cannot explain itself.
	 *
	 * <p>A year showing 2.63 gross and −7.64 withheld reads as an error until the refund behind it
	 * is findable.
	 *
	 * @param amount the cash the broker moved, as the broker states it. The withheld figures invert
	 *     it; this table does not, so the two can be told apart.
	 */
	public record IncomeTaxBooking(int year, String kind, int records, BigDecimal amount) {
	}

	/** The standalone tax bookings, by year and kind — the itemisation behind the tax figures. */
	public List<IncomeTaxBooking> incomeTaxBookings() {
		Map<String, IncomeTaxBooking> totals = new LinkedHashMap<>();
		for (IncomeHistoryRepository.StoredIncome stored : inReportCurrency()) {
			if (!stored.observed().kind().isTaxMovement()) {
				continue;
			}
			int year = stored.observed().at().getYear();
			String kind = stored.observed().kind().name();
			totals.merge(year + "|" + kind,
					new IncomeTaxBooking(year, kind, 1, zeroIfNull(stored.observed().amount())),
					(existing, added) -> new IncomeTaxBooking(existing.year(), existing.kind(),
							existing.records() + added.records(),
							existing.amount().add(added.amount())));
		}
		// Stated as a comparator rather than smuggled through a reversed string key, which put
		// TAX_RETURN before TAX for no reason a reader could find: most recent year first, kinds
		// alphabetical within it.
		List<IncomeTaxBooking> out = new ArrayList<>(totals.values());
		out.sort(Comparator.comparing(IncomeTaxBooking::year).reversed()
				.thenComparing(IncomeTaxBooking::kind));
		return List.copyOf(out);
	}

	/**
	 * One year's income and the tax on it, most recent first.
	 *
	 * <p>The withheld column is the one a tax return is checked against, so it carries both parts:
	 * what was held back from the payments, and what the standalone bookings charged or refunded in
	 * that year. {@code net} is income alone — a refund is not something the account earned.
	 *
	 * @param taxBookings how many standalone bookings the year's withheld figure includes, so a
	 *     year made up only of those still renders a tax figure rather than a dash
	 */
	public record IncomeByYear(int year, BigDecimal net, BigDecimal gross, BigDecimal withheld,
			int records, int covered, int taxBookings) {

		/** Whether a gross is known for this year — tax bookings never carry one. */
		public boolean covers() {
			return this.covered > 0;
		}

		public boolean hasWithheld() {
			return this.covered > 0 || this.taxBookings > 0;
		}
	}

	public List<IncomeByYear> incomeByYear() {
		Map<Integer, IncomeByYear> totals = new TreeMap<>(Collections.reverseOrder());
		for (IncomeHistoryRepository.StoredIncome stored : inReportCurrency()) {
			int year = stored.observed().at().getYear();
			totals.merge(year, yearRow(year, stored),
					(existing, added) -> new IncomeByYear(existing.year(),
							existing.net().add(added.net()), existing.gross().add(added.gross()),
							existing.withheld().add(added.withheld()),
							existing.records() + added.records(),
							existing.covered() + added.covered(),
							existing.taxBookings() + added.taxBookings()));
		}
		return List.copyOf(totals.values());
	}

	private static IncomeByYear yearRow(int year, IncomeHistoryRepository.StoredIncome stored) {
		BigDecimal amount = zeroIfNull(stored.observed().amount());
		if (stored.observed().kind().isTaxMovement()) {
			// Its whole contribution is tax: nothing earned, no gross, and the sign inverted so
			// cash leaving reads as tax taken.
			return new IncomeByYear(year, BigDecimal.ZERO, BigDecimal.ZERO, amount.negate(),
					0, 0, 1);
		}
		return new IncomeByYear(year, amount, zeroIfNull(stored.grossAmount()),
				zeroIfNull(stored.taxAmount()), 1, stored.enriched() ? 1 : 0, 0);
	}

	private static BigDecimal zeroIfNull(BigDecimal value) {
		// Only inside a sum, where a missing figure must contribute nothing. What it must never do
		// is reach a column: the covered count is what says whether the sum means anything.
		return Objects.isNull(value) ? BigDecimal.ZERO : value;
	}

	private static String textOr(String value, String fallback) {
		return Objects.isNull(value) || value.isBlank() ? fallback : value;
	}

	/**
	 * One instrument's realized total, largest gain first.
	 *
	 * <p>Proceeds and cost are carried alongside the gain because the gain alone cannot be
	 * checked: €40 realized says nothing about whether it came from €1,040 against €1,000 or
	 * €140 against €100, and those are different facts about a position.
	 */
	/**
	 * @param taxWithheld stored withholding summed over this name's sales; refunds negative
	 * @param taxedSales how many of them carry a stored figure — zero means unknown, not none
	 */
	public record ByInstrument(String isin, String name, BigDecimal gain, BigDecimal quantity,
			BigDecimal proceeds, BigDecimal cost, int sales, BigDecimal taxWithheld,
			int taxedSales) {

		/** Absent tax must never render as 0.00: unknown and asked-and-none are different. */
		public boolean taxKnown() {
			return this.taxedSales > 0;
		}
	}

	public List<ByInstrument> byInstrument() {
		Map<String, ByInstrument> totals = new LinkedHashMap<>();
		for (RealizedLedgerService.Sale sale : this.sales) {
			BigDecimal tax = Objects.isNull(sale.tax()) ? BigDecimal.ZERO : sale.tax();
			int taxed = Objects.isNull(sale.tax()) ? 0 : 1;
			totals.merge(sale.isin(),
					new ByInstrument(sale.isin(), sale.name(), sale.gain(), sale.quantity(),
							sale.proceeds(), sale.cost(), 1, tax, taxed),
					(existing, added) -> new ByInstrument(existing.isin(), existing.name(),
							existing.gain().add(added.gain()),
							existing.quantity().add(added.quantity()),
							existing.proceeds().add(added.proceeds()),
							existing.cost().add(added.cost()),
							existing.sales() + added.sales(),
							existing.taxWithheld().add(added.taxWithheld()),
							existing.taxedSales() + added.taxedSales()));
		}
		List<ByInstrument> out = new ArrayList<>(totals.values());
		out.sort(Comparator.comparing(ByInstrument::gain).reversed());
		return List.copyOf(out);
	}

	/**
	 * One period's realized total, with the running total to date.
	 *
	 * @param cumulative every period up to and including this one. Computed here rather than in
	 *     the template because it depends on the order of the whole series, and a running total
	 *     assembled during rendering is one that silently changes when the table is re-sorted.
	 */
	/**
	 * @param taxWithheld stored withholding summed over the period's sales; refunds negative
	 * @param taxedSales how many of them carry a stored figure — zero means unknown, not none
	 */
	public record ByPeriod(String key, BigDecimal gain, BigDecimal cumulative, int sales,
			BigDecimal taxWithheld, int taxedSales) {

		public boolean taxKnown() {
			return this.taxedSales > 0;
		}
	}

	/**
	 * One calendar year's realized total, most recent first.
	 *
	 * <p>The gross halves exist because withholding is charged per winning sale and refunded per
	 * losing one, so a tax display legitimately reads higher than the net — a comparison the net
	 * alone cannot support, and day-level series cannot either: they net inside each day.
	 *
	 * @param grossGains the year's winning sales summed alone
	 * @param grossLosses the losing sales alone, negative or zero
	 */
	/**
	 * @param taxWithheld stored withholding summed over the year's sales; refunds negative
	 * @param taxedSales how many of them carry a stored figure — zero means unknown, not none
	 */
	public record ByYear(int year, BigDecimal gain, BigDecimal grossGains, BigDecimal grossLosses,
			BigDecimal cumulative, int sales, BigDecimal taxWithheld, int taxedSales) {

		public boolean taxKnown() {
			return this.taxedSales > 0;
		}
	}

	public List<ByYear> byYear() {
		Map<Integer, BigDecimal> gains = new TreeMap<>();
		Map<Integer, BigDecimal> losses = new TreeMap<>();
		for (RealizedLedgerService.Sale sale : this.sales) {
			Map<Integer, BigDecimal> side = sale.gain().signum() >= 0 ? gains : losses;
			side.merge(sale.when().getYear(), sale.gain(), BigDecimal::add);
		}
		List<ByYear> out = new ArrayList<>();
		for (ByPeriod period : byPeriod(Granularity.YEAR)) {
			int year = Integer.parseInt(period.key());
			out.add(new ByYear(year, period.gain(),
					gains.getOrDefault(year, BigDecimal.ZERO),
					losses.getOrDefault(year, BigDecimal.ZERO),
					period.cumulative(), period.sales(),
					// Straight off the period row: one tax aggregation, so the year strip and
					// the month table can never disagree.
					period.taxWithheld(), period.taxedSales()));
		}
		return List.copyOf(out);
	}

	/** The report date's own year, present once any sale has landed in it. */
	public Optional<ByYear> currentYear() {
		return byYear().stream()
				.filter(year -> year.year() == this.date.getYear())
				.findFirst();
	}

	/**
	 * The period the report date falls in, at any grouping, present once a sale has landed in it.
	 *
	 * <p>Empty and zero are different answers: a period with no sales has no row at all, and a
	 * caller that substituted zero would report a flat week where there was no trading.
	 */
	public Optional<ByPeriod> current(Granularity granularity) {
		String key = keyFor(this.date, granularity);
		return byPeriod(granularity).stream()
				.filter(period -> period.key().equals(key))
				.findFirst();
	}

	/** The report date's own day — the newest row of the Daily grouping. */
	public Optional<ByPeriod> today() {
		return current(Granularity.DAY);
	}

	/**
	 * One instrument's share of the current year's losing sales.
	 *
	 * <p>Exists because the by-instrument table cannot answer this: it nets a name's losses away
	 * inside its total, so €2 226 of losing sales showed while only €267 of net-negative names did
	 * — and the difference read as an error rather than as exits below cost inside net winners.
	 *
	 * @param worstSale the single worst exit, dated, so a surprising total names a transaction
	 */
	public record YearLoss(String isin, String name, BigDecimal loss, int sales,
			BigDecimal worstSale, LocalDate worstOn) {
	}

	/** The current year's losing sales by instrument, worst total first. */
	public List<YearLoss> currentYearLosses() {
		Map<String, YearLoss> byName = new LinkedHashMap<>();
		for (RealizedLedgerService.Sale sale : this.sales) {
			if (sale.when().getYear() != this.date.getYear() || sale.gain().signum() >= 0) {
				continue;
			}
			byName.merge(sale.isin(),
					new YearLoss(sale.isin(), sale.name(), sale.gain(), 1, sale.gain(),
							sale.when()),
					(existing, added) -> new YearLoss(existing.isin(), existing.name(),
							existing.loss().add(added.loss()), existing.sales() + 1,
							existing.worstSale().min(added.worstSale()),
							existing.worstSale().compareTo(added.worstSale()) <= 0
									? existing.worstOn() : added.worstOn()));
		}
		List<YearLoss> out = new ArrayList<>(byName.values());
		out.sort(Comparator.comparing(YearLoss::loss));
		return List.copyOf(out);
	}

	/**
	 * How periods are grouped.
	 *
	 * <p>All four exist because each hides the one below it: a year hides a bad quarter inside a
	 * good one, and a month hides the single day that made it.
	 */
	public enum Granularity {
		DAY("Daily", "Day"),
		WEEK("Weekly", "Week"),
		MONTH("Monthly", "Month"),
		YEAR("Yearly", "Year");

		private final String label;

		private final String heading;

		Granularity(String label, String heading) {
			this.label = label;
			this.heading = heading;
		}

		/** The identifier the page uses — element ids, {@code data-grain}, the series map. */
		public String key() {
			return name().toLowerCase(Locale.ROOT);
		}

		/** What the switch is labelled. */
		public String label() {
			return this.label;
		}

		/** What the period column is headed once this grouping is showing. */
		public String heading() {
			return this.heading;
		}
	}

	/** The grouping a reader who changes nothing is looking at. */
	public static final Granularity DEFAULT_GRAIN = Granularity.MONTH;

	/**
	 * One grouping, rendered whole — table rows and a finished chart.
	 *
	 * @param chart static SVG, so the card is not empty where no script runs
	 */
	public record Grain(String key, String label, String heading, boolean initial,
			List<ByPeriod> rows, String chart, List<String> ranks) {

		/**
		 * The id its sort radios and rules key on.
		 *
		 * <p>Prefixed because the groupings are named for periods and so is a table below them:
		 * bare, the year grouping and income-by-year shared an element id and a radio group, and
		 * sorting one silently reordered the other.
		 */
		public String sortId() {
			return "per-" + this.key;
		}
	}

	/**
	 * All four groupings, each rendered, so switching between them needs no script.
	 *
	 * <p>Every grouping is in the file rather than fetched: a report is read from a chat
	 * attachment or an archive folder, with no route back to the server that built it.
	 */
	public List<Grain> grains() {
		List<Grain> out = new ArrayList<>();
		for (Granularity granularity : Granularity.values()) {
			List<ByPeriod> rows = byPeriod(granularity).stream().map(PnlReport::rounded).toList();
			out.add(new Grain(granularity.key(), granularity.label(), granularity.heading(),
					granularity == DEFAULT_GRAIN, rows, PeriodChart.svg(rows), periodRanks(rows)));
		}
		return List.copyOf(out);
	}

	/**
	 * The rules that make the grouping switch work without any script at all.
	 *
	 * <p>Written because these reports are read as an attachment: Telegram's viewer strips
	 * {@code <script>}, so a switch built on JavaScript renders its control and does nothing when
	 * it is moved.
	 *
	 * <p>The sibling combinator rather than {@code :has()}: this has to work in whatever engine
	 * the viewer embeds, not only a current one.
	 *
	 * <p>Only the showing rules are held back from browsers that do run script: there the radio
	 * is still the state, and the page's own draw reads it. The highlight applies in both.
	 *
	 * <p>Attribute values are unquoted on purpose. A {@code <style>} element is raw text, so an
	 * escaped quote would arrive as {@code &quot;} and break the selector — and every key here is
	 * an enum name lowercased, so it is a valid identifier by construction.
	 */
	public String grainCss() {
		StringBuilder css = new StringBuilder();
		for (Granularity granularity : Granularity.values()) {
			String key = granularity.key();
			css.append("#grain-").append(key).append(":checked~.periodhead label[for=grain-")
					.append(key).append("]{color:var(--accent);border-color:var(--accent)}\n");
			css.append("html:not(.js) #grain-").append(key).append(":checked~[data-grain=")
					.append(key).append("]{display:block}\n");
		}
		return css.toString();
	}

	/** The tables worth re-sorting: the short ones are already as ordered as they can usefully be. */
	public List<SortableTable> sortableTables() {
		List<SortableTable> out = new ArrayList<>();
		out.add(new SortableTable("inst", 7, 5, true));
		out.add(new SortableTable("inc", 5, 4, true));
		// One per grouping, prefixed: "year" is also an income table below, and a shared id
		// would put both on one radio group.
		for (Granularity granularity : Granularity.values()) {
			out.add(new SortableTable("per-" + granularity.key(), 5, 0, true));
		}
		out.add(new SortableTable("kind", 5, 4, true));
		out.add(new SortableTable("year", 5, 0, true));
		out.add(new SortableTable("tax", 4, 0, true));
		return List.copyOf(out);
	}

	/** Ranks for one grouping's table, aligned to that grain's rows. */
	private static List<String> periodRanks(List<ByPeriod> rows) {
		return ColumnRanks.of(rows, List.of(
				// Zero-padded keys, so ordering them as text orders them in time.
				ColumnRanks.byName(ByPeriod::key),
				Comparator.comparingInt(ByPeriod::sales),
				ColumnRanks.byFigure(ByPeriod::gain),
				ColumnRanks.byFigure(ByPeriod::cumulative),
				ColumnRanks.byFigure(row -> row.taxKnown() ? row.taxWithheld() : null)));
	}

	/** Ranks for the by-instrument table, aligned to {@link #byInstrument()}. */
	public List<String> instrumentRanks() {
		return ColumnRanks.of(byInstrument(), List.of(
				ColumnRanks.byName(ByInstrument::name),
				Comparator.comparingInt(ByInstrument::sales),
				ColumnRanks.byFigure(ByInstrument::quantity),
				ColumnRanks.byFigure(ByInstrument::proceeds),
				ColumnRanks.byFigure(ByInstrument::cost),
				ColumnRanks.byFigure(ByInstrument::gain),
				// Null where the broker never sent a figure, so the column sorts it as unknown
				// rather than as nothing withheld.
				ColumnRanks.byFigure(row -> row.taxKnown() ? row.taxWithheld() : null)));
	}

	/** Ranks for the income-by-instrument table, aligned to {@link #incomeByInstrument()}. */
	public List<String> incomeRanks() {
		return ColumnRanks.of(incomeByInstrument(), List.of(
				ColumnRanks.byName(IncomeByInstrument::name),
				Comparator.comparingInt(IncomeByInstrument::records),
				ColumnRanks.byFigure(row -> row.covers() ? row.gross() : null),
				ColumnRanks.byFigure(row -> row.covers() ? row.withheld() : null),
				ColumnRanks.byFigure(IncomeByInstrument::net)));
	}

	/** Ranks for the income-by-kind table, aligned to {@link #incomeWithoutInstrument()}. */
	public List<String> kindRanks() {
		return ColumnRanks.of(incomeWithoutInstrument(), List.of(
				ColumnRanks.byName(IncomeByKind::kind),
				Comparator.comparingInt(IncomeByKind::records),
				ColumnRanks.byFigure(row -> row.covers() ? row.gross() : null),
				ColumnRanks.byFigure(row -> row.covers() ? row.withheld() : null),
				ColumnRanks.byFigure(IncomeByKind::net)));
	}

	/** Ranks for the income-by-year table, aligned to {@link #incomeByYear()}. */
	public List<String> yearRanks() {
		return ColumnRanks.of(incomeByYear(), List.of(
				Comparator.comparingInt(IncomeByYear::year),
				Comparator.comparingInt(IncomeByYear::records),
				ColumnRanks.byFigure(row -> row.covers() ? row.gross() : null),
				ColumnRanks.byFigure(row -> row.hasWithheld() ? row.withheld() : null),
				ColumnRanks.byFigure(IncomeByYear::net)));
	}

	/** Ranks for the standalone tax bookings, aligned to {@link #incomeTaxBookings()}. */
	public List<String> taxRanks() {
		return ColumnRanks.of(incomeTaxBookings(), List.of(
				Comparator.comparingInt(IncomeTaxBooking::year),
				ColumnRanks.byName(IncomeTaxBooking::kind),
				Comparator.comparingInt(IncomeTaxBooking::records),
				ColumnRanks.byFigure(IncomeTaxBooking::amount)));
	}

	/** The rules that let a reader re-sort these tables without any script. */
	public String sortCss() {
		return SortableTable.rules(sortableTables());
	}

	public List<ByPeriod> byMonth() {
		return byPeriod(Granularity.MONTH);
	}

	/**
	 * Both groupings, for the page to switch between without a rebuild.
	 *
	 * <p>Serialised into the page rather than fetched: a report is a file that has to keep working
	 * from a mail attachment, an archive folder, or a phone with no route back to this server. The
	 * figures are the same ones the tables render — the page picks a grouping, never a number.
	 */
	public Map<String, List<ByPeriod>> series() {
		Map<String, List<ByPeriod>> out = new LinkedHashMap<>();
		for (Granularity granularity : Granularity.values()) {
			out.put(granularity.key(),
					byPeriod(granularity).stream().map(PnlReport::rounded).toList());
		}
		return out;
	}

	/**
	 * Scaled before serialisation, so the page formats a figure rather than rounding one.
	 *
	 * <p>Sent raw, a gain of 1452.025 reaches JavaScript as a double and is rounded there by different
	 * rules than the renderer applies — the table said 1,452.02 and the chart beside it said 1,452.03. A
	 * one-cent disagreement between two numbers on one page makes both unreliable and neither checkable.
	 *
	 * <p>Rounding here leaves exactly one rounding, done in the engine's own arithmetic.
	 */
	private static ByPeriod rounded(ByPeriod period) {
		return new ByPeriod(period.key(),
				period.gain().setScale(2, RoundingMode.HALF_UP),
				period.cumulative().setScale(2, RoundingMode.HALF_UP),
				period.sales(),
				period.taxWithheld().setScale(2, RoundingMode.HALF_UP),
				period.taxedSales());
	}

	/**
	 * Realized totals per period, most recent first, each carrying the running total.
	 *
	 * <p>The cumulative is accumulated oldest-first and the result is then reversed, so the newest
	 * row's cumulative is the report total. Accumulating in display order would produce a column
	 * that counts backwards and still looks like a running total.
	 */
	public List<ByPeriod> byPeriod(Granularity granularity) {
		Map<String, BigDecimal> gains = new TreeMap<>();
		Map<String, Integer> counts = new TreeMap<>();
		Map<String, BigDecimal> taxes = new TreeMap<>();
		Map<String, Integer> taxed = new TreeMap<>();
		for (RealizedLedgerService.Sale sale : this.sales) {
			String key = keyFor(sale.when(), granularity);
			gains.merge(key, sale.gain(), BigDecimal::add);
			counts.merge(key, 1, Integer::sum);
			if (Objects.nonNull(sale.tax())) {
				taxes.merge(key, sale.tax(), BigDecimal::add);
				taxed.merge(key, 1, Integer::sum);
			}
		}

		List<ByPeriod> ascending = new ArrayList<>();
		BigDecimal running = BigDecimal.ZERO;
		for (Map.Entry<String, BigDecimal> entry : gains.entrySet()) {
			running = running.add(entry.getValue());
			ascending.add(new ByPeriod(entry.getKey(), entry.getValue(), running,
					counts.get(entry.getKey()),
					taxes.getOrDefault(entry.getKey(), BigDecimal.ZERO),
					taxed.getOrDefault(entry.getKey(), 0)));
		}
		List<ByPeriod> out = new ArrayList<>(ascending);
		Collections.reverse(out);
		return List.copyOf(out);
	}

	/** Public so a caller can ask whether two dates fall in the same period, one definition. */
	public static String keyFor(LocalDate when, Granularity granularity) {
		// Zero-padded, because these keys are sorted as text: "2026-9" would sort after
		// "2026-10" and put the running total out of order without anything looking wrong.
		return switch (granularity) {
			case YEAR -> String.valueOf(when.getYear());
			case MONTH -> "%04d-%02d".formatted(when.getYear(), when.getMonthValue());
			// ISO week, with ISO's own week-based year: the days around New Year belong to a week
			// that can sit in the adjacent year, and pairing an ISO week number with the calendar
			// year would file 29 December 2025 under 2025-W01 — a week that runs in 2026.
			case WEEK -> "%04d-W%02d".formatted(
					when.get(IsoFields.WEEK_BASED_YEAR),
					when.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR));
			case DAY -> when.toString();
		};
	}
}
