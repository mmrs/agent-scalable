package capital.scalable.agent.ingest.model;

/** What the ingest layer copies from the broker, one cadence and one freshness record each. */
public enum IngestDataset {

	/** Holdings, watchlist, account total and cash, read together. */
	SNAPSHOT,

	/** The CLI session's mode. */
	SESSION,

	/** The transaction feed with its cash movements, income and details. */
	TRANSACTIONS
}
