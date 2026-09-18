package capital.scalable.agent.broker.entity;

/**
 * What a stored transaction is, at the level the broker's feed discriminates on.
 *
 * <p>An enum, unlike the sibling {@code kind}, and the difference is whose vocabulary it is.
 * {@code kind} carries the broker's, which is open-ended: a value the code does not know is data,
 * not corruption.
 *
 * <p>{@code type} is ours, closed, written here only. An unrecognised value means a document
 * nobody in this codebase wrote, and failing the load is the right answer.
 *
 * <p>Every query filters on it and every read maps to the record it names. Nothing dispatches on
 * {@code _class}: that holds a Java class name, so a package move would rewrite what every stored
 * document means.
 */
public enum TransactionType {

	/** A security transaction — the broker's {@code SECURITY_TRANSACTION}, a buy or a sell. */
	SECURITY,

	/** A cash transaction: income, tax, and the cash movements. */
	CASH
}
