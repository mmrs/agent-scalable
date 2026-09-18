package capital.scalable.agent.broker.entity;

import java.time.Instant;

/**
 * A transaction the broker itemises further, fetched one detail call at a time.
 *
 * <p>Trades and income only, enforced by which records implement it rather than by
 * {@code sealed} — see {@link CachedTransaction} for why it cannot be.
 *
 * <p>A cash movement has no {@code tax_details} to ask for, so it cannot reach an enrichment work
 * list: it is not this type. That is why the hierarchy is worth having rather than merely tidy.
 *
 * <p>The figures themselves stay on each record: a trade's tax is itemised four ways plus a fee,
 * an income record's is a single total. Only the stamp is common.
 */
public interface EnrichableTransaction extends CachedTransaction {

	/** When the detail record was fetched; null marks it still awaiting enrichment. */
	Instant enrichedAt();
}
