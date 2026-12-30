package capital.scalable.agent.cash.model;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

/**
 * The cash records kept beside income: money entering or leaving the account, and the broker's fees.
 *
 * <p>An allow-list, like {@code IncomeKind} and for the same reason. A dividend is money the
 * account earned; a deposit is money the user sent it. Folding them together would answer "how much
 * did I pay in" with a figure the bank never moved.
 *
 * <p>{@link #FEE} is stored but is no movement of the user's, so it stays out of every in, out and
 * net. The swap kinds and the {@code REINVESTMENT_*} subtypes are deliberately absent: each needs its
 * own decision about what it means to a total.
 */
public enum CashFlowKind {

	/** Money paid into the account. Positive, as the broker signs it. */
	DEPOSIT,

	/** Money taken out. The broker signs it negative, and the sign is kept. */
	WITHDRAWAL,

	/** A transfer in from another Scalable account. Unseen on this account so far. */
	CASH_TRANSFER_IN,

	/** A transfer out to another Scalable account. Unseen on this account so far. */
	CASH_TRANSFER_OUT,

	/** A fee booked on its own, such as the PRIME subscription. The broker signs it negative. */
	FEE;

	/** Whether the user moved this money. A fee is a cost: counted as paid out, it would hide the loss. */
	public boolean isMovement() {
		return this != FEE;
	}

	/** The kinds that are movements, as the store's queries want them. */
	public static List<String> movementKinds() {
		return Arrays.stream(values()).filter(CashFlowKind::isMovement).map(Enum::name).toList();
	}

	/**
	 * Whether this kind brings money in. Read off the kind, never off the amount's sign: a
	 * corrected withdrawal can arrive positive, and it is still not a deposit.
	 */
	public boolean isInbound() {
		return this == DEPOSIT || this == CASH_TRANSFER_IN;
	}

	/**
	 * The kind this cash type names, or empty when it is one this agent does not count.
	 *
	 * <p>Empty rather than a fallback constant: an unknown type must stay dropped, where the feed's
	 * other cash rows already are, rather than be admitted under a name nobody chose.
	 */
	public static Optional<CashFlowKind> of(String cashTransactionType) {
		if (Objects.isNull(cashTransactionType) || cashTransactionType.isBlank()) {
			return Optional.empty();
		}
		String normalised = cashTransactionType.strip().toUpperCase(Locale.ROOT);
		return Arrays.stream(values()).filter(kind -> kind.name().equals(normalised)).findFirst();
	}
}
