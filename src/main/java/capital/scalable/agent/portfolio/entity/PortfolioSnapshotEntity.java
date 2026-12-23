package capital.scalable.agent.portfolio.entity;

import java.time.Instant;
import java.util.List;

import org.bson.types.Decimal128;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * The last portfolio read the ingest stored, whole: holdings, watchlist and the broker's totals
 * from one read, so no reader pairs holdings from one read with a total from another.
 *
 * <p>One document, replaced on each successful read. A figure the broker did not give is null.
 */
@Document(PortfolioSnapshotEntity.COLLECTION)
public record PortfolioSnapshotEntity(

		@Id String id,

		Instant observedAt,

		String currency,

		List<HeldLine> holdings,

		List<WatchedLine> watchlist,

		Decimal128 total,

		Decimal128 cash,

		List<String> unpricedIsins,

		List<String> issues,

		long brokerCalls) {

	public static final String COLLECTION = "portfolio_snapshot";

	public static final String CURRENT = "current";

	public record HeldLine(String isin, String name, String ticker, Decimal128 quantity, Decimal128 price,
			Decimal128 averageCost, String currency, Decimal128 previousClose, Decimal128 reportedValue,
			boolean staleQuote) {
	}

	public record WatchedLine(String isin, String name, String ticker, Decimal128 price, String currency,
			boolean staleQuote, Decimal128 previousClose) {
	}
}
