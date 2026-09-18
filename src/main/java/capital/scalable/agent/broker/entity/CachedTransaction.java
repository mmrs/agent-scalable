package capital.scalable.agent.broker.entity;

import java.time.Instant;
import java.time.LocalDateTime;

import org.bson.types.Decimal128;

/**
 * One record from the broker's transaction feed, whatever kind it is.
 *
 * <p>The members every shape shares, and no more. A trade adds a quantity and a four-way tax
 * split, income a single total and the instrument that paid it, a cash movement neither — so each
 * keeps its own fields instead of the collection carrying columns meaningless to most rows.
 *
 * <p>A modelling device, not a persistence mechanism. Nothing reads the collection as a mixed
 * stream: each repository filters to its own {@link #type()} and maps to its own record. The
 * hierarchy names the spine and lets {@link EnrichableTransaction} say which kinds enrich.
 *
 * <p>Not {@code sealed}, and not by preference: §1 puts each entity in its own domain package,
 * and outside a named module a sealed type may only permit its own package.
 *
 * <p>Nothing relied on is lost. What keeps a cash movement out of the enrichment path is not
 * implementing {@link EnrichableTransaction}, which holds either way.
 *
 */
public interface CachedTransaction {

	/**
	 * The one collection every kind is stored in.
	 *
	 * <p>Here rather than on each {@code @Document}: three records share it, and §2 puts the name
	 * in one place so it cannot drift.
	 */
	String COLLECTION = "broker_transactions";

	/** The broker's own transaction id, which is the document id for every kind. */
	String id();

	/**
	 * UTC wall time off the one clock, so it compares with the broker's timestamps.
	 *
	 * <p>A trade's is its execution instant; a cash record's is midnight of its event date.
	 */
	LocalDateTime occurredAt();

	/** The stored discriminator. Queried on; never derived from {@code _class}. */
	TransactionType type();

	/** The broker's own vocabulary: BUY, SELL, DISTRIBUTION, INTEREST, TAX, DEPOSIT… */
	String kind();

	String status();

	String name();

	Decimal128 amount();

	/**
	 * The currency the broker stated, or null where the record predates its being read.
	 *
	 * <p>Null means never observed, the rule absent tax already follows. A total treats it as the
	 * report's own currency; nothing writes a value in to make it look observed.
	 */
	String currency();

	/** Last written, not first seen: a refetch rewrites the row whether or not it changed. */
	Instant lastSyncedAt();
}
