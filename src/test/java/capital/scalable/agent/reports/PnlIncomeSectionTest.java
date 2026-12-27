package capital.scalable.agent.reports;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.BaseIT;
import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.engine.service.RealizedLedgerService;
import capital.scalable.agent.income.model.IncomeKind;
import capital.scalable.agent.income.model.ObservedIncome;
import capital.scalable.agent.income.repository.IncomeHistoryRepository.StoredIncome;
import capital.scalable.agent.reports.model.PnlReport;
import capital.scalable.agent.reports.model.ReportDocument;
import capital.scalable.agent.reports.model.ReportDocument.Table;
import capital.scalable.agent.reports.service.ReportDocumentService;

import org.springframework.beans.factory.annotation.Autowired;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

/**
 * Income on the P&amp;L page: two tables, stated coverage, and no contact with the realized figures.
 *
 * <p>The last of those is the one worth a test. The realized total is the number a tax
 * reconciliation is built on, and folding a dividend into it would change what it means with
 * nothing on the page to show that it had changed.
 */
class PnlIncomeSectionTest extends BaseIT {

	@Autowired
	private ReportDocumentService documents;

	private static RealizedLedgerService.Sale sale(String isin, String name, String day,
			String proceeds, String cost) {
		return new RealizedLedgerService.Sale(LocalDate.parse(day), isin, name, new BigDecimal("10"),
				new BigDecimal(proceeds), new BigDecimal(cost), null);
	}

	private static StoredIncome income(String id, String when, IncomeKind kind, String isin,
			String name, String net, String gross, String tax) {
		return new StoredIncome(
				new ObservedIncome(id, LocalDateTime.parse(when), kind, "SETTLED", isin, name,
						"EUR", new BigDecimal(net)),
				gross == null ? null : new BigDecimal(gross),
				tax == null ? null : new BigDecimal(tax),
				gross == null ? null : Instant.parse("2026-08-23T10:00:00Z"));
	}

	private static PnlReport report(List<RealizedLedgerService.Sale> sales,
			List<StoredIncome> income) {
		BigDecimal total = sales.stream().map(RealizedLedgerService.Sale::gain)
				.reduce(BigDecimal.ZERO, BigDecimal::add);
		return new PnlReport(LocalDate.of(2026, 8, 9), null, "EUR", SessionMode.READ_ONLY,
				"MONITOR", sales, List.of(), total, income, 0);
	}

	private static final StoredIncome DISTRIBUTION = income("CASH_1", "2026-08-03T00:00:00",
			IncomeKind.DISTRIBUTION, "CNE100000296", "BYD Co H", "9.95", "12.07", "2.12");

	private static final StoredIncome INTEREST = income("CASH_2", "2026-04-01T00:00:00",
			IncomeKind.INTEREST, null, "", "3.39", "4.60", "1.21");

	/** The year rows the page shows, summed. */
	private static BigDecimal net(PnlReport report) {
		return report.incomeByYear().stream().map(PnlReport.IncomeByYear::net)
				.reduce(BigDecimal.ZERO, BigDecimal::add);
	}

	private static BigDecimal withheld(PnlReport report) {
		return report.incomeByYear().stream().map(PnlReport.IncomeByYear::withheld)
				.reduce(BigDecimal.ZERO, BigDecimal::add);
	}

	@Test
	@DisplayName("income never moves a realized figure")
	void realizedFiguresAreUntouched() {
		List<RealizedLedgerService.Sale> sales =
				List.of(sale("A", "Alpha", "2026-03-10", "1200", "1000"));

		PnlReport without = report(sales, List.of());
		PnlReport with = report(sales, List.of(DISTRIBUTION, INTEREST));

		// The same objects, computed the same way, whatever income sits beside them.
		assertThat(with.total()).isEqualByComparingTo(without.total());
		assertThat(with.byInstrument()).isEqualTo(without.byInstrument());
		assertThat(with.byYear()).isEqualTo(without.byYear());
		assertThat(with.knownTax())
				.as("realized withholding is a sale's, and a dividend's must not join it")
				.isEqualByComparingTo(without.knownTax());
	}

	@Test
	@DisplayName("interest is reported without being forced into the instrument grouping")
	void interestIsNotAnInstrumentRow() {
		PnlReport report = report(List.of(), List.of(DISTRIBUTION, INTEREST));

		assertThat(report.incomeByInstrument()).singleElement()
				.satisfies(row -> assertThat(row.name()).isEqualTo("BYD Co H"));
		assertThat(report.incomeWithoutInstrument()).singleElement()
				.satisfies(row -> {
					assertThat(row.kind()).isEqualTo("INTEREST");
					assertThat(row.net()).isEqualByComparingTo(new BigDecimal("3.39"));
				});
	}

	@Test
	@DisplayName("no kind is lost between the two tables")
	void everyRecordIsInExactlyOneTable() {
		// The failure this guards is silent: a record fitting neither table simply vanishes, and
		// the section still totals to something that looks complete.
		List<StoredIncome> all = List.of(DISTRIBUTION, INTEREST,
				income("CASH_3", "2025-12-01T00:00:00", IncomeKind.TAX, "US6837121457", "Tax",
						"-0.13", "-0.13", "0.00"),
				income("CASH_4", "2025-10-27T00:00:00", IncomeKind.TAX_RETURN, null, "", "12.65",
						"12.65", "0.00"));
		PnlReport report = report(List.of(), all);

		int grouped = report.incomeByInstrument().stream()
				.mapToInt(PnlReport.IncomeByInstrument::records).sum();
		int flat = report.incomeWithoutInstrument().stream()
				.mapToInt(PnlReport.IncomeByKind::records).sum();

		// Every record is accounted for: the income ones across the two tables, the tax ones
		// through the withheld figure. Nothing may fall between them.
		assertThat(grouped + flat + report.taxBookingRecords()).isEqualTo(all.size());
		assertThat(grouped + flat).isEqualTo(report.incomeRecords());
		assertThat(report.incomeByYear().stream()
				.mapToInt(row -> row.records() + row.taxBookings()).sum())
				.as("the year table covers every record too, or it is a third partial view")
				.isEqualTo(all.size());
		assertThat(net(report))
				.as("income only: 9.95 + 3.39. The tax charge and the refund are not earnings")
				.isEqualByComparingTo(new BigDecimal("13.34"));
		assertThat(withheld(report))
				.as("2.12 + 1.21 withheld, plus the bookings sign-flipped: 0.13 charged, 12.65 refunded")
				.isEqualByComparingTo(new BigDecimal("-9.19"));
	}

	@Test
	@DisplayName("an unenriched record counts as received, and contributes no withheld figure")
	void unenrichedContributesNoTax() {
		StoredIncome unenriched = income("CASH_9", "2026-08-05T00:00:00",
				IncomeKind.DISTRIBUTION, "US1", "Unenriched", "5.00", null, null);
		PnlReport report = report(List.of(), List.of(DISTRIBUTION, unenriched));

		assertThat(net(report)).isEqualByComparingTo(new BigDecimal("14.95"));
		assertThat(withheld(report))
				.as("2.12 alone — the unenriched record contributes nothing, not zero")
				.isEqualByComparingTo(new BigDecimal("2.12"));
		assertThat(report.incomeFullyCovered()).isFalse();
		assertThat(report.enrichedIncome()).isEqualTo(1);
		String text = ReportText.of(this.documents.of(report));
		assertThat(text)
				.as("partial coverage has to be stated where the figure is read")
				.contains("2 record(s), 1 of 2 carrying the gross and withheld figures");
		assertThat(text)
				.as("no tax bookings here, so none are listed")
				.doesNotContain("Standalone tax bookings");
	}

	@Test
	@DisplayName("an unenriched row renders a dash, never 0.00")
	void unenrichedRendersADash() {
		StoredIncome unenriched = income("CASH_9", "2026-08-05T00:00:00",
				IncomeKind.DISTRIBUTION, "US1", "Unenriched", "5.00", null, null);

		String text = ReportText.of(this.documents.of(report(List.of(), List.of(unenriched))));

		// Unknown and asked-and-none are different claims, and 0.00 states the second one.
		assertThat(text).contains("Unenriched").contains("—");
	}

	@Test
	@DisplayName("a tax booking does not count against coverage it can never reach")
	void taxBookingsAreNotCounted() {
		// A standalone tax booking carries no gross, so no detail fetch will ever cover it.
		// Counting it would leave the report permanently saying "58 of 62" and reading as a
		// fetch that keeps failing.
		StoredIncome refund = income("CASH_4", "2025-10-27T00:00:00", IncomeKind.TAX_RETURN, null,
				"", "12.65", null, null);
		PnlReport report = report(List.of(), List.of(DISTRIBUTION, INTEREST, refund));

		assertThat(ReportText.of(this.documents.of(report)))
				.as("the section counts income alone and lists the booking apart")
				.contains("2 record(s). Net is what reached the account")
				.contains("Standalone tax bookings");
		assertThat(report.coverableIncome()).isEqualTo(2);
		assertThat(report.incomeFullyCovered())
				.as("both records a detail record can cover are covered")
				.isTrue();
		assertThat(net(report))
				.as("income alone: 9.95 + 3.39. A refund is cash, but it is not something earned")
				.isEqualByComparingTo(new BigDecimal("13.34"));
		// Where it went instead: the figure a tax return is checked against.
		assertThat(withheld(report))
				.as("2.12 + 1.21 withheld from the payments, less the 12.65 refunded")
				.isEqualByComparingTo(new BigDecimal("-9.32"));
	}

	@Test
	@DisplayName("a year's withheld figure names the tax bookings behind it")
	void taxBookingsAreVisibleBehindTheYearFigure() {
		// One distribution withholding 0.78, and an 8.42 refund. The
		// year's withheld figure is negative, which is correct and reads as an error unless the
		// refund is findable — this is the assertion that keeps it findable.
		StoredIncome distribution = income("d1", "2023-11-20T00:00:00", IncomeKind.DISTRIBUTION,
				"US1", "Alpha", "1.85", "2.63", "0.78");
		StoredIncome refund = income("r1", "2023-09-12T00:00:00", IncomeKind.TAX_RETURN, null, "",
				"8.42", null, null);
		PnlReport report = report(List.of(), List.of(distribution, refund));

		assertThat(report.incomeByYear()).singleElement().satisfies(row -> {
			assertThat(row.records()).as("one payment; the refund is not one").isEqualTo(1);
			assertThat(row.taxBookings()).as("named on the row, not merely carried").isEqualTo(1);
			assertThat(row.withheld()).isEqualByComparingTo(new BigDecimal("-7.64"));
		});
		assertThat(report.incomeTaxBookings()).singleElement().satisfies(row -> {
			assertThat(row.year()).isEqualTo(2023);
			assertThat(row.kind()).isEqualTo("TAX_RETURN");
			assertThat(row.amount())
					.as("as the broker states it: cash in is positive, the withheld column inverts")
					.isEqualByComparingTo(new BigDecimal("8.42"));
		});

		String text = ReportText.of(this.documents.of(report));
		assertThat(text).contains("Standalone tax bookings").contains("+1 tax")
				.contains("8.42");
	}

	@Test
	@DisplayName("every tax booking reaches the itemisation, none is only a total")
	void everyTaxBookingIsItemised() {
		List<StoredIncome> bookings = List.of(
				income("r1", "2023-09-12T00:00:00", IncomeKind.TAX_RETURN, null, "", "8.42", null, null),
				income("r2", "2025-10-27T00:00:00", IncomeKind.TAX_RETURN, null, "", "12.65", null, null),
				income("t1", "2025-12-01T00:00:00", IncomeKind.TAX, "US4", "US4", "-0.13", null, null),
				income("t2", "2025-12-01T00:00:00", IncomeKind.TAX, "US5", "US5", "-0.27", null, null));
		PnlReport report = report(List.of(), bookings);

		assertThat(report.incomeTaxBookings())
				.extracting(PnlReport.IncomeTaxBooking::records)
				.as("four records across the rows, whatever they group into")
				.satisfies(counts -> assertThat(counts.stream().mapToInt(Integer::intValue).sum())
						.isEqualTo(4));
		assertThat(report.incomeTaxBookings())
				.as("most recent year first")
				.extracting(PnlReport.IncomeTaxBooking::year)
				.startsWith(2025);
	}

	@Test
	@DisplayName("income in another currency is named, never summed into the total")
	void foreignCurrencyIsExcluded() {
		StoredIncome dollars = new StoredIncome(
				new ObservedIncome("CASH_USD", java.time.LocalDateTime.parse("2026-06-01T00:00:00"),
						IncomeKind.DISTRIBUTION, "SETTLED", "US1", "Dollar payer", "USD",
						new BigDecimal("40.00")),
				new BigDecimal("50.00"), new BigDecimal("10.00"),
				java.time.Instant.parse("2026-08-23T10:00:00Z"));
		PnlReport report = report(List.of(), List.of(DISTRIBUTION, dollars));

		// Adding it would be wrong by the exchange rate; converting it would invent one.
		assertThat(net(report)).isEqualByComparingTo(new BigDecimal("9.95"));
		assertThat(report.hasForeignCurrencyIncome()).isTrue();
		assertThat(report.foreignCurrencyIncome()).isEqualTo(1);
		assertThat(report.coverableIncome()).as("coverage counts what the totals do").isEqualTo(report.incomeRecords());
		assertThat(report.incomeByInstrument())
				.as("the tables read the same filtered list as the totals, or they disagree")
				.singleElement()
				.satisfies(row -> assertThat(row.name()).isEqualTo("BYD Co H"));
	}

	@Test
	@DisplayName("an account with no income says so, rather than showing measured zeroes")
	void emptyIncomeReadsAsNone() {
		String text = ReportText.of(this.documents.of(report(
				List.of(sale("A", "Alpha", "2026-03-10", "1200", "1000")), List.of())));

		assertThat(text).contains("No income records cached");
		assertThat(text).doesNotContain("Income by year");
	}

	@Test
	@DisplayName("both tables and the year table reach the page")
	void sectionRenders() {
		String text = ReportText.of(this.documents.of(report(List.of(), List.of(DISTRIBUTION, INTEREST))));

		assertThat(text).contains("By instrument")
				.contains("Without an instrument")
				.contains("Income by year")
				.contains("BYD Co H")
				.contains("Interest")
				.contains("12.07")
				.contains("2.12");
	}

	@Test
	@DisplayName("every income table is sortable, and opens on the order the reader expects")
	void incomeTablesSortLikeTheRest() {
		ReportDocument document = this.documents.of(report(List.of(),
				List.of(DISTRIBUTION, INTEREST,
						income("t", "2023-04-02T09:00:00", IncomeKind.TAX_RETURN, null, null,
								"7.64", null, null))));

		// Money tables largest-first, year tables newest-first.
		assertThat(document.blocks()).filteredOn(Table.class::isInstance)
				.extracting(block -> ((Table) block).sort(), block -> ((Table) block).descending())
				.as("by instrument, without an instrument, by year, standalone tax bookings")
				.containsExactly(tuple(4, true), tuple(4, true), tuple(0, true), tuple(0, true));
	}

	@Test
	@DisplayName("the kind table is ordered by net, not by name")
	void incomeWithoutInstrumentLeadsWithTheLargest() {
		PnlReport report = report(List.of(),
				List.of(income("d", "2026-05-04T09:00:00", IncomeKind.DISTRIBUTION, null, null,
								"2.12", null, null),
						income("i", "2026-04-02T09:00:00", IncomeKind.INTEREST, null, null,
								"90.00", null, null)));

		// Alphabetically DISTRIBUTION leads; by net it does not.
		assertThat(report.incomeWithoutInstrument())
				.extracting(PnlReport.IncomeByKind::kind)
				.containsExactly("INTEREST", "DISTRIBUTION");
	}
}
