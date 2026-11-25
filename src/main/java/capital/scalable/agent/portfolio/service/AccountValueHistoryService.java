package capital.scalable.agent.portfolio.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import capital.scalable.agent.cash.model.ObservedCashFlow;
import capital.scalable.agent.cash.service.CashFlowService;
import capital.scalable.agent.cash.service.ProjectionCalculatorService;
import capital.scalable.agent.portfolio.entity.AccountValueEntity;
import capital.scalable.agent.portfolio.entity.AccountValueEntity.Source;
import capital.scalable.agent.portfolio.repository.AccountValueRepository;

import org.springframework.stereotype.Service;

/**
 * The account's value day by day, with net contribution and lifetime P/L beside it.
 *
 * <p>Only the total is stored. Net contribution is recomputed from the cash store for each day with
 * the projection's own rule, so a corrected movement corrects every day after it, and lifetime P/L
 * is the stored total less that figure — the projection's definition, applied per day.
 */
@Service
public class AccountValueHistoryService {

	private final AccountValueRepository repository;

	private final CashFlowService cashFlow;

	private final ProjectionCalculatorService calculator;

	public AccountValueHistoryService(AccountValueRepository repository, CashFlowService cashFlow,
			ProjectionCalculatorService calculator) {
		this.repository = repository;
		this.cashFlow = cashFlow;
		this.calculator = calculator;
	}

	/**
	 * One day: the most trusted source's total, and what it implies.
	 *
	 * @param contribution null, and lifetime with it, when the cash history does not reach this day
	 */
	public record Point(LocalDate date, BigDecimal total, BigDecimal contribution,
			BigDecimal lifetime, Source source) {
	}

	/** Reconstruction against the broker's own figures, on the days both exist. */
	public record Comparison(int days, BigDecimal meanAbsGap, BigDecimal maxAbsGap,
			LocalDate worstDay) {
	}

	/** Every stored day in this currency through {@code through}, oldest first. */
	public List<Point> series(String currency, LocalDate through) {
		Map<LocalDate, AccountValueEntity> best = new LinkedHashMap<>();
		for (AccountValueEntity row : rows(currency)) {
			LocalDate date = LocalDate.parse(row.date());
			if (date.isAfter(through)) {
				continue;
			}
			best.merge(date, row, (held, next) ->
					next.source().ordinal() < held.source().ordinal() ? next : held);
		}

		List<ObservedCashFlow> movements = this.cashFlow.sinceFirst(through).movements().stream()
				.sorted(Comparator.comparing(ObservedCashFlow::at))
				.toList();
		LocalDate firstMovement = movements.isEmpty() ? null
				: movements.get(0).at().toLocalDate();

		List<Point> points = new ArrayList<>(best.size());
		int upTo = 0;
		for (Map.Entry<LocalDate, AccountValueEntity> day : best.entrySet()) {
			LocalDate date = day.getKey();
			while (upTo < movements.size()
					&& !movements.get(upTo).at().toLocalDate().isAfter(date)) {
				upTo++;
			}
			BigDecimal total = day.getValue().total().bigDecimalValue();
			BigDecimal contribution = null;
			BigDecimal lifetime = null;
			if (Objects.nonNull(firstMovement) && !date.isBefore(firstMovement)) {
				contribution = this.calculator.contribution(movements.subList(0, upTo), 0, null)
						.settled().net();
				lifetime = total.subtract(contribution);
			}
			points.add(new Point(date, total, contribution, lifetime, day.getValue().source()));
		}
		return List.copyOf(points);
	}

	/** Null when no day holds both a report's figure and a reconstruction. */
	public Comparison compare(String currency) {
		Map<String, BigDecimal> reported = new LinkedHashMap<>();
		Map<String, BigDecimal> rebuilt = new LinkedHashMap<>();
		for (AccountValueEntity row : rows(currency)) {
			if (row.source() == Source.REPORT) {
				reported.put(row.date(), row.total().bigDecimalValue());
			}
			else if (row.source() == Source.RECONSTRUCTED) {
				rebuilt.put(row.date(), row.total().bigDecimalValue());
			}
		}
		BigDecimal sum = BigDecimal.ZERO;
		BigDecimal max = BigDecimal.ZERO;
		LocalDate worst = null;
		int days = 0;
		for (Map.Entry<String, BigDecimal> day : reported.entrySet()) {
			BigDecimal other = rebuilt.get(day.getKey());
			if (Objects.isNull(other)) {
				continue;
			}
			BigDecimal gap = other.subtract(day.getValue()).abs();
			sum = sum.add(gap);
			days++;
			if (gap.compareTo(max) > 0) {
				max = gap;
				worst = LocalDate.parse(day.getKey());
			}
		}
		if (days == 0) {
			return null;
		}
		return new Comparison(days,
				sum.divide(BigDecimal.valueOf(days), 2, RoundingMode.HALF_UP),
				max.setScale(2, RoundingMode.HALF_UP), worst);
	}

	/** A row with no currency counts as the account's, as everywhere else. */
	private List<AccountValueEntity> rows(String currency) {
		return this.repository.findAllByOrderByDateAsc().stream()
				.filter(row -> Objects.isNull(currency) || Objects.isNull(row.currency())
						|| row.currency().equalsIgnoreCase(currency))
				.toList();
	}
}
