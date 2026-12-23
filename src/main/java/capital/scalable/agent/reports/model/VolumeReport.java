package capital.scalable.agent.reports.model;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;

import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.broker.service.TradeNormaliserService;
import capital.scalable.agent.engine.model.Trade;

/**
 * How much was traded, per period, ready to render.
 *
 * <p>A buy counts at its amount; a sale at its value before the tax the broker withheld, since
 * the stored amount is settled cash. A sale whose tax is not stored yet counts at its settled
 * amount and is counted in {@code settledOnly}, never given an estimated tax.
 *
 * @param trades every counted trade, valued
 * @param settledOnly sales counted at settled cash because their tax detail has not arrived
 * @param foreignCurrencyTrades trades left out because their currency is not this report's
 */
public record VolumeReport(
		LocalDate date,
		LocalTime generatedAt,
		String currency,
		SessionMode sessionMode,
		String agentMode,
		List<Valued> trades,
		long settledOnly,
		long foreignCurrencyTrades,
		long brokerCalls) {

	/** The grouping a reader who changes nothing is looking at. */
	public static final Granularity DEFAULT_GRAIN = Granularity.MONTH;

	public VolumeReport {
		trades = List.copyOf(trades);
	}

	/** One trade and what it counts for. */
	public record Valued(LocalDate when, Trade.Kind kind, BigDecimal value) {
	}

	public static VolumeReport from(LocalDate date, LocalTime generatedAt, String currency,
			SessionMode sessionMode, String agentMode, TradeNormaliserService.CachedLedger ledger,
			long brokerCalls) {
		List<Valued> valued = new ArrayList<>();
		long settledOnly = 0;
		for (Trade trade : ledger.trades()) {
			BigDecimal value = trade.amount().abs();
			if (trade.kind() == Trade.Kind.SELL) {
				BigDecimal tax = ledger.taxes().get(trade);
				if (Objects.isNull(tax)) {
					settledOnly++;
				}
				else {
					value = value.add(tax);
				}
			}
			valued.add(new Valued(trade.when(), trade.kind(), value));
		}
		return new VolumeReport(date, generatedAt, currency, sessionMode, agentMode, valued,
				settledOnly, ledger.foreignCurrency(), brokerCalls);
	}

	/** One period: what was bought, sold, and both together. */
	public record ByPeriod(String key, BigDecimal volume, BigDecimal bought, BigDecimal sold,
			int trades) {
	}

	/**
	 * Per period, most recent first, each figure rounded once here so the table, the chart and a
	 * chat answer all read the same cents. A period with no trade has no row.
	 */
	public List<ByPeriod> byPeriod(Granularity granularity) {
		Map<String, BigDecimal> bought = new TreeMap<>();
		Map<String, BigDecimal> sold = new TreeMap<>();
		Map<String, Integer> counts = new TreeMap<>();
		for (Valued trade : this.trades) {
			String key = Granularity.keyFor(trade.when(), granularity);
			Map<String, BigDecimal> side = trade.kind() == Trade.Kind.BUY ? bought : sold;
			side.merge(key, trade.value(), BigDecimal::add);
			counts.merge(key, 1, Integer::sum);
		}
		List<ByPeriod> out = new ArrayList<>();
		for (Map.Entry<String, Integer> entry : counts.entrySet()) {
			BigDecimal in = rounded(bought.getOrDefault(entry.getKey(), BigDecimal.ZERO));
			BigDecimal outflow = rounded(sold.getOrDefault(entry.getKey(), BigDecimal.ZERO));
			out.add(new ByPeriod(entry.getKey(), in.add(outflow), in, outflow, entry.getValue()));
		}
		Collections.reverse(out);
		return List.copyOf(out);
	}

	/** The period the report date falls in; empty, not zero, when nothing traded in it. */
	public Optional<ByPeriod> current(Granularity granularity) {
		String key = Granularity.keyFor(this.date, granularity);
		return byPeriod(granularity).stream()
				.filter(period -> period.key().equals(key))
				.findFirst();
	}

	/** The whole history and the three current periods, for the headline strip. */
	public record Current(String label, Optional<ByPeriod> period) {
	}

	/** No Today card, as on the cash flow report: most days trade nothing. */
	public List<Current> headline() {
		return List.of(
				new Current("Overall", overall()),
				new Current("This week", current(Granularity.WEEK)),
				new Current("This month", current(Granularity.MONTH)),
				new Current("This year", current(Granularity.YEAR)));
	}

	/** Every trade held as one period, summed before rounding; empty when nothing traded. */
	public Optional<ByPeriod> overall() {
		if (this.trades.isEmpty()) {
			return Optional.empty();
		}
		BigDecimal bought = BigDecimal.ZERO;
		BigDecimal sold = BigDecimal.ZERO;
		for (Valued trade : this.trades) {
			if (trade.kind() == Trade.Kind.BUY) {
				bought = bought.add(trade.value());
			}
			else {
				sold = sold.add(trade.value());
			}
		}
		BigDecimal in = rounded(bought);
		BigDecimal outflow = rounded(sold);
		return Optional.of(new ByPeriod("overall", in.add(outflow), in, outflow,
				this.trades.size()));
	}

	public boolean hasTrades() {
		return !this.trades.isEmpty();
	}

	/** "412 trade(s)". */
	public String dateline() {
		return "%d trade(s)".formatted(this.trades.size());
	}

	/** The P&amp;L's rule: a sign where one is known, the code where it is not. */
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

	private static BigDecimal rounded(BigDecimal value) {
		return value.setScale(2, RoundingMode.HALF_UP);
	}
}
