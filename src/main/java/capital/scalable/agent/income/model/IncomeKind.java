package capital.scalable.agent.income.model;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

/**
 * The cash records counted as income.
 *
 * <p>An allow-list, not a mapping of everything the feed carries: {@code DEPOSIT},
 * {@code WITHDRAWAL}, {@code FEE} and the rest are cash movement, and admitting an unrecognised
 * kind would put a withdrawal into a table headed "income".
 */
public enum IncomeKind {

	/** A dividend or fund distribution — the only kind that names an instrument. */
	DISTRIBUTION,

	/** Interest on the cash balance. Carries no instrument and no description. */
	INTEREST,

	/** A tax booking standing on its own, rather than withheld against a payment. */
	TAX,

	/** A refund of tax previously withheld. */
	TAX_RETURN;

	/**
	 * Whether this kind is a tax movement rather than income.
	 *
	 * <p>A standalone {@code TAX} or {@code TAX_RETURN} is not a payment the account received; it
	 * is tax charged or refunded on its own.
	 *
	 * <p>Its amount therefore belongs in a withheld figure rather than a total of what was earned,
	 * and its sign inverts on the way: cash leaving is tax taken.
	 */
	public boolean isTaxMovement() {
		return this == TAX || this == TAX_RETURN;
	}

	/**
	 * Whether the broker itemises this kind into a gross and a withheld figure.
	 *
	 * <p>False for the tax bookings, and not as a shortcut: a standalone {@code TAX} or
	 * {@code TAX_RETURN} <em>is</em> the tax, so no payment was withheld from it and the detail
	 * record carries no {@code tax_details} at all.
	 *
	 * <p>Verified live on 23.08.2026, where enrichment refused one and would have gone on
	 * refusing it after every restart.
	 *
	 * <p>These records are therefore never sent to the detail endpoint and never counted in the
	 * coverage the report states — asking would spend a call to be told what is already known.
	 */
	public boolean carriesWithholding() {
		return !isTaxMovement();
	}

	/** The kinds a detail record can add figures to, as the work-list query wants them. */
	public static List<String> withholdingKinds() {
		return Arrays.stream(values()).filter(IncomeKind::carriesWithholding)
				.map(Enum::name).toList();
	}

	/**
	 * The kind this cash type names, or empty when it is one the agent does not count as income.
	 *
	 * <p>Empty rather than a fallback constant: an unknown type must leave the record where the
	 * feed's other cash rows already are — dropped — not admitted under a name nobody chose.
	 */
	public static Optional<IncomeKind> of(String cashTransactionType) {
		if (Objects.isNull(cashTransactionType) || cashTransactionType.isBlank()) {
			return Optional.empty();
		}
		String normalised = cashTransactionType.strip().toUpperCase(Locale.ROOT);
		return Arrays.stream(values()).filter(kind -> kind.name().equals(normalised)).findFirst();
	}
}
