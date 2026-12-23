package capital.scalable.agent.ingest.service;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import lombok.extern.slf4j.Slf4j;

import capital.scalable.agent.broker.client.ScClient;
import capital.scalable.agent.broker.service.TradeNormaliserService;
import capital.scalable.agent.cash.model.ObservedCashFlow;
import capital.scalable.agent.cash.service.CashFlowService;
import capital.scalable.agent.engine.model.Trade;
import capital.scalable.agent.income.model.ObservedIncome;
import capital.scalable.agent.income.repository.IncomeHistoryRepository;
import capital.scalable.agent.portfolio.entity.AccountValueEntity;
import capital.scalable.agent.portfolio.entity.AccountValueEntity.Source;
import capital.scalable.agent.portfolio.model.PriceBar;
import capital.scalable.agent.portfolio.repository.AccountValueRepository;
import capital.scalable.agent.portfolio.service.AccountValueHistoryService;
import capital.scalable.agent.portfolio.repository.PriceHistoryRepository;

import org.bson.types.Decimal128;
import org.springframework.stereotype.Service;

/**
 * Fills the days before capture began, from two sources kept apart so each checks the other.
 *
 * <p>{@link Source#REPORT}: the broker's own total and cash as an archived Portfolio Brief or
 * Projection printed it, the later of the two where a day has both.
 *
 * <p>{@link Source#RECONSTRUCTED}: the trade history's holdings at stored closes, plus cash walked
 * back from the newest broker-stated cash. A day with an unpriced holding is skipped.
 *
 * <p>Order fees are not stored, so the rebuilt cash drifts by them; the report days measure how far.
 *
 * <p>Idempotent: both write by day and source, and never touch an observed row.
 */
@Slf4j
@Service
public class AccountValueBackfillService {

	/** How old a close may be and still price a day: a long weekend plus a holiday. */
	private static final int CLOSE_LOOKBACK_DAYS = 7;

	private static final BigDecimal NO_POSITION = new BigDecimal("0.000001");

	private final AccountValueRepository repository;

	private final TradeNormaliserService trades;

	private final ScClient client;

	private final PriceHistoryRepository prices;

	private final CashFlowService cashFlow;

	private final IncomeHistoryRepository income;

	private final AccountValueHistoryService history;

	private final ZoneId localZone;

	private final Clock clock;

	public AccountValueBackfillService(AccountValueRepository repository,
			TradeNormaliserService trades, ScClient client,
			PriceHistoryRepository prices, CashFlowService cashFlow,
			IncomeHistoryRepository income, AccountValueHistoryService history,
			ZoneId localZone, Clock clock) {
		this.repository = repository;
		this.trades = trades;
		this.client = client;
		this.prices = prices;
		this.cashFlow = cashFlow;
		this.income = income;
		this.history = history;
		this.localZone = localZone;
		this.clock = clock;
	}

	/** What one pass wrote, and how the reconstruction compares with the reports. */
	public record Result(int reconstructedDays,
			int unpricedDays, LocalDate reconstructedFrom, LocalDate reconstructedTo,
			AccountValueHistoryService.Comparison comparison, List<String> problems) {
	}

	/** Both passes, in the account's currency, for every day before today. */
	public Result backfill() {
		LocalDate today = LocalDate.now(this.clock.withZone(this.localZone));
		return backfill(this.cashFlow.sinceFirst(today).currency(), today);
	}

	Result backfill(String currency, LocalDate today) {
		List<String> problems = new ArrayList<>();
		Rebuilt rebuilt = reconstruct(currency, problems);
		this.repository.saveAll(rebuilt.rows());

		return new Result(rebuilt.rows().size(), rebuilt.unpriced(),
				rebuilt.rows().isEmpty() ? null : LocalDate.parse(rebuilt.rows().get(0).date()),
				rebuilt.rows().isEmpty() ? null
						: LocalDate.parse(rebuilt.rows().get(rebuilt.rows().size() - 1).date()),
				this.history.compare(currency), List.copyOf(problems));
	}

	// ── A: the reconstruction ───────────────────────────────────────────────

	private record Rebuilt(List<AccountValueEntity> rows, int unpriced) {
	}

	private record Flow(LocalDate date, BigDecimal amount) {
	}

	private Rebuilt reconstruct(String currency, List<String> problems) {
		Optional<AccountValueEntity> anchor = this.repository.findAllByOrderByDateAsc().stream()
				.filter(row -> row.source() != Source.RECONSTRUCTED)
				.filter(row -> Objects.nonNull(row.cash()))
				.max(Comparator.comparing(AccountValueEntity::date)
						.thenComparing(row -> -row.source().ordinal()));
		if (anchor.isEmpty()) {
			problems.add("No day states the broker's cash yet, so cash cannot be walked back; "
					+ "run again after the monitor has kept a day.");
			return new Rebuilt(List.of(), 0);
		}
		LocalDate anchorDay = LocalDate.parse(anchor.get().date());
		BigDecimal anchorCash = anchor.get().cash().bigDecimalValue();

		TradeNormaliserService.CachedLedger cached = this.trades.cachedForLedger(this.client);
		if (cached.foreignCurrency() > 0) {
			// Left out of the ledger, so their holdings are missing from every rebuilt day.
			problems.add(cached.foreignCurrency() + " trade(s) in another currency are not in the "
					+ "rebuild, so a day holding them reads low.");
		}
		List<Trade> history = cached.trades().stream()
				.filter(trade -> Objects.nonNull(trade.when()) && Objects.nonNull(trade.isin())
						&& Objects.nonNull(trade.quantity()) && Objects.nonNull(trade.amount()))
				.sorted(Comparator.comparing(Trade::when))
				.toList();
		if (history.size() < cached.trades().size()) {
			problems.add((cached.trades().size() - history.size()) + " trade(s) without a date, "
					+ "instrument, quantity or amount were left out of the rebuild.");
		}
		if (history.isEmpty()) {
			problems.add("No cached trades, so no holdings to price.");
			return new Rebuilt(List.of(), 0);
		}

		List<Flow> flows = flows(history, anchorDay, currency, problems);
		List<String> isins = history.stream().map(Trade::isin).distinct().toList();
		Map<String, List<PriceBar>> bars = this.prices.between(isins, LocalDate.of(1970, 1, 1),
				anchorDay);
		LocalDate firstClose = bars.values().stream()
				.flatMap(List::stream)
				.map(PriceBar::date)
				.min(LocalDate::compareTo)
				.orElse(anchorDay);
		LocalDate start = firstClose.isAfter(history.get(0).when()) ? firstClose
				: history.get(0).when();

		List<AccountValueEntity> rows = new ArrayList<>();
		int unpriced = 0;
		Map<String, BigDecimal> held = new LinkedHashMap<>();
		int nextTrade = 0;
		String firstGap = null;
		for (LocalDate day = history.get(0).when(); day.isBefore(anchorDay); day = day.plusDays(1)) {
			while (nextTrade < history.size() && !history.get(nextTrade).when().isAfter(day)) {
				Trade trade = history.get(nextTrade++);
				BigDecimal quantity = trade.quantity().abs();
				BigDecimal signed = trade.kind() == Trade.Kind.BUY ? quantity : quantity.negate();
				held.merge(trade.isin(), signed, BigDecimal::add);
			}
			if (day.isBefore(start) || day.getDayOfWeek() == DayOfWeek.SATURDAY
					|| day.getDayOfWeek() == DayOfWeek.SUNDAY) {
				continue;
			}
			BigDecimal securities = BigDecimal.ZERO;
			String gap = null;
			int positions = 0;
			for (Map.Entry<String, BigDecimal> position : held.entrySet()) {
				if (position.getValue().abs().compareTo(NO_POSITION) < 0) {
					continue;
				}
				if (position.getValue().signum() < 0) {
					// More sold than bought: a split the trade history does not show. Not priced.
					gap = position.getKey() + ", negative quantity";
					break;
				}
				Optional<BigDecimal> close = closeOn(bars.get(position.getKey()), day, currency);
				if (close.isEmpty()) {
					gap = position.getKey();
					break;
				}
				securities = securities.add(position.getValue().multiply(close.get()));
				positions++;
			}
			if (Objects.nonNull(gap)) {
				unpriced++;
				if (Objects.isNull(firstGap)) {
					firstGap = day + " (" + gap + ")";
				}
				continue;
			}
			BigDecimal cash = cashOn(day, anchorDay, anchorCash, flows);
			String date = day.toString();
			rows.add(new AccountValueEntity(AccountValueEntity.idOf(date, Source.RECONSTRUCTED), date,
					Source.RECONSTRUCTED, currency, new Decimal128(securities.add(cash)),
					new Decimal128(cash), day.atTime(LocalTime.MAX).atZone(this.localZone).toInstant(),
					positions + " position(s) at stored closes; cash walked back from "
							+ anchorDay + ", order fees not included"));
		}
		if (unpriced > 0) {
			problems.add(unpriced + " weekday(s) skipped for a holding with no stored close, the "
					+ "first " + firstGap + ".");
		}
		log.info("Account value reconstructed for {} day(s), {} skipped", rows.size(), unpriced);
		return new Rebuilt(rows, unpriced);
	}

	/** The last close on or before the day, within the lookback, in the account's currency. */
	private static Optional<BigDecimal> closeOn(List<PriceBar> series, LocalDate day,
			String currency) {
		if (Objects.isNull(series)) {
			return Optional.empty();
		}
		PriceBar found = null;
		for (PriceBar bar : series) {
			if (bar.date().isAfter(day)) {
				continue;
			}
			if (Objects.isNull(found) || bar.date().isAfter(found.date())) {
				found = bar;
			}
		}
		if (Objects.isNull(found) || found.date().isBefore(day.minusDays(CLOSE_LOOKBACK_DAYS))
				|| Objects.isNull(found.close())
				|| (Objects.nonNull(found.currency()) && Objects.nonNull(currency)
						&& !found.currency().equalsIgnoreCase(currency))) {
			return Optional.empty();
		}
		return Optional.of(found.close());
	}

	/** Everything that moved cash, signed as the account saw it. */
	private List<Flow> flows(List<Trade> history, LocalDate through, String currency,
			List<String> problems) {
		List<Flow> flows = new ArrayList<>();
		for (Trade trade : history) {
			// Already net of withheld tax, as the ledger reads it; fees are separate and not stored.
			BigDecimal cash = trade.amount().abs();
			flows.add(new Flow(trade.when(), trade.kind() == Trade.Kind.BUY ? cash.negate() : cash));
		}
		for (ObservedCashFlow movement : this.cashFlow.sinceFirst(through)
				.movements()) {
			if (CashFlowService.isSettled(movement) && Objects.nonNull(movement.amount())) {
				flows.add(new Flow(movement.at().toLocalDate(), movement.amount()));
			}
		}
		int foreign = 0;
		for (IncomeHistoryRepository.StoredIncome stored : this.income.all()) {
			ObservedIncome one = stored.observed();
			if (Objects.isNull(one.amount()) || Objects.isNull(one.at())
					|| one.at().toLocalDate().isAfter(through)) {
				continue;
			}
			if (Objects.nonNull(one.currency()) && Objects.nonNull(currency)
					&& !one.currency().equalsIgnoreCase(currency)) {
				foreign++;
			}
			else {
				flows.add(new Flow(one.at().toLocalDate(), one.amount()));
			}
		}
		if (foreign > 0) {
			problems.add(foreign + " income payment(s) in another currency are not in the rebuilt cash.");
		}
		return flows;
	}

	/** Cash at the end of {@code day}: the anchor's cash less every flow after the day. */
	private static BigDecimal cashOn(LocalDate day, LocalDate anchorDay, BigDecimal anchorCash,
			List<Flow> flows) {
		BigDecimal after = BigDecimal.ZERO;
		for (Flow flow : flows) {
			if (flow.date().isAfter(day) && !flow.date().isAfter(anchorDay)) {
				after = after.add(flow.amount());
			}
		}
		return anchorCash.subtract(after);
	}
}
