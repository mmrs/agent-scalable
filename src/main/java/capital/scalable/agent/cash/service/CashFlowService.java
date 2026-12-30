package capital.scalable.agent.cash.service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.Optional;

import capital.scalable.agent.cash.model.ObservedCashFlow;
import capital.scalable.agent.cash.repository.CashFlowHistoryRepository;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * What entered and left the account over a period.
 *
 * <p>Two totals, always. A movement the broker has confirmed is not yet one it has settled, and
 * they are different facts: money the user has sent, and money the broker has cleared. A figure
 * that picked one silently would answer the same question differently tomorrow.
 */
@Service
public class CashFlowService {

	/**
	 * The statuses that mean the cash has actually moved.
	 *
	 * <p>Every terminal spelling the normaliser admits, not just {@code settled}. It admits six —
	 * the five terminal ones plus {@code confirmed} — and matching only one here would store a
	 * {@code COMPLETED} movement and then report it forever as money still in flight.
	 *
	 * <p>{@code confirmed} is the one deliberately absent: that is money sent and not yet cleared,
	 * which is the whole distinction the two bases exist to carry.
	 */
	private static final Set<String> SETTLED =
			Set.of("settled", "executed", "filled", "completed", "done");

	private final CashFlowHistoryRepository cash;

	private final String accountCurrency;

	public CashFlowService(CashFlowHistoryRepository cash,
			@Value("${agent.currency}") String accountCurrency) {
		this.cash = cash;
		this.accountCurrency = accountCurrency;
	}

	/**
	 * One settlement basis: what came in, what went out, and the net of the two.
	 *
	 * @param in the sum of inbound movements, positive
	 * @param out the sum of outbound movements, negative as the broker signs them
	 * @param net {@code in + out}, which is the money actually put in over the period
	 */
	public record Totals(BigDecimal in, BigDecimal out, BigDecimal net, int movements) {
	}

	/**
	 * A period's cash flow on both bases, with the movements it summed.
	 *
	 * @param coversWholePeriod false when the stored history begins after {@code from}, so the
	 *     totals describe less than was asked for
	 * @param earliestHeld the first movement the store holds, or null when it holds none — what
	 *     makes a partial answer checkable rather than merely flagged
	 */
	public record Period(
			LocalDate from,
			LocalDate to,
			String currency,
			Totals settled,
			Totals allStatuses,
			boolean coversWholePeriod,
			LocalDateTime earliestHeld,
			List<ObservedCashFlow> movements,
			long foreignCurrency) {

		/**
		 * Whether the two bases describe the same set of movements.
		 *
		 * <p>Every part, not just the net. A confirmed +1000 and a confirmed −1000 in one period
		 * leave the nets equal while the settled basis holds neither, and a caller told the bases
		 * agree would report unsettled money as cleared.
		 */
		public boolean basesAgree() {
			return agree(this.settled, this.allStatuses);
		}
	}

	/** Whether two bases hold the same movements: count, in and out, not only the net. */
	public static boolean agree(Totals settled, Totals allStatuses) {
		return settled.movements() == allStatuses.movements()
				&& settled.in().compareTo(allStatuses.in()) == 0
				&& settled.out().compareTo(allStatuses.out()) == 0;
	}

	/**
	 * Cash flow between two dates, both ends inclusive — what a person means by a calendar period.
	 */
	public Period between(LocalDate from, LocalDate to) {
		List<ObservedCashFlow> found = this.cash.between(
				from.atStartOfDay(), to.atTime(LocalTime.MAX));
		// The rule income has had since it was built and trades gained in this change: figures in
		// different currencies are never added, and never converted at a rate nobody supplied.
		// Cash was the one kind left summing them into a net that prints one sign.
		List<ObservedCashFlow> movements = found.stream()
				.filter(this::inAccountCurrency)
				.toList();
		long foreign = found.size() - movements.size();

		Optional<LocalDateTime> earliest = this.cash.earliest();
		// A total over a history that starts after the question does is not the answer to the
		// question. Said rather than silently rounded off.
		boolean covers = earliest.isPresent()
				&& !earliest.get().toLocalDate().isAfter(from);

		return new Period(from, to, this.accountCurrency,
				totals(movements.stream().filter(CashFlowService::isSettled).toList()),
				totals(movements),
				covers, earliest.orElse(null), movements, foreign);
	}

	/**
	 * Everything stored, from the first movement through {@code to}; an empty period when nothing
	 * is stored, so a caller never totals from a start date it made up.
	 */
	public Period sinceFirst(LocalDate to) {
		return between(this.cash.earliest().map(LocalDateTime::toLocalDate).orElse(to), to);
	}

	/** Every fee the broker booked on its own, summed as it signs them: negative. */
	public BigDecimal fees() {
		return this.cash.fees().stream()
				.filter(this::inAccountCurrency)
				.map(ObservedCashFlow::amount)
				.reduce(BigDecimal.ZERO, BigDecimal::add);
	}

	/**
	 * Whether this movement is in the currency the account reports in.
	 *
	 * <p>A movement with none stated counts as the account's: null means never observed, the same
	 * reading the ledger and the income tables give it.
	 */
	private boolean inAccountCurrency(ObservedCashFlow movement) {
		return Objects.isNull(movement.currency())
				|| Objects.isNull(this.accountCurrency)
				|| movement.currency().equalsIgnoreCase(this.accountCurrency);
	}

	public static Totals totals(List<ObservedCashFlow> movements) {
		BigDecimal in = movements.stream()
				.filter(movement -> movement.kind().isInbound())
				.map(ObservedCashFlow::amount)
				.reduce(BigDecimal.ZERO, BigDecimal::add);
		BigDecimal out = movements.stream()
				.filter(movement -> !movement.kind().isInbound())
				.map(ObservedCashFlow::amount)
				.reduce(BigDecimal.ZERO, BigDecimal::add);
		// A sum, not a subtraction: the broker signs withdrawals negative and the sign is kept, so
		// there is no direction here for anyone to get the wrong way round.
		return new Totals(in, out, in.add(out), movements.size());
	}

	/**
	 * Whether the broker has settled this movement.
	 *
	 * <p>Compared case-insensitively because the feed mixes spellings.
	 */
	public static boolean isSettled(ObservedCashFlow movement) {
		return Objects.nonNull(movement.status())
				&& SETTLED.contains(movement.status().strip().toLowerCase(Locale.ROOT));
	}
}
