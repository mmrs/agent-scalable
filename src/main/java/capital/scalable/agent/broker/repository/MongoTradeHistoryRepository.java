package capital.scalable.agent.broker.repository;

import capital.scalable.agent.platform.model.MassRetraction;
import capital.scalable.agent.platform.model.StoredDecimal;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import lombok.extern.slf4j.Slf4j;
import org.bson.types.Decimal128;

import capital.scalable.agent.broker.entity.CachedTradeEntity;
import capital.scalable.agent.broker.entity.TransactionType;
import capital.scalable.agent.broker.entity.ReconciliationStampEntity;
import capital.scalable.agent.broker.model.ObservedTrade;
import capital.scalable.agent.engine.model.Trade;

import org.springframework.data.domain.Limit;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Repository;

/**
 * Settled transactions in MongoDB, one document each.
 *
 * <p>An adapter over {@link TradeHistoryDocumentRepository}. Writing is a plain save because the
 * document id is the broker's transaction id: the same transaction written twice is one document,
 * so nothing has to delete a day's rows to keep them unique.
 *
 * <p>A retracted transaction therefore lingers rather than vanishing. That is deliberate — its
 * {@code status} and {@code cancelled} travel with it, so the filter can reject it on read, and
 * keeping the row beats deleting the evidence that it existed.
 */
@Slf4j
@Repository
public class MongoTradeHistoryRepository implements TradeHistoryRepository {

	private final TradeHistoryDocumentRepository documents;

	private final ReconciliationStampDocumentRepository stamps;

	private final MongoTemplate template;

	public MongoTradeHistoryRepository(TradeHistoryDocumentRepository documents,
			ReconciliationStampDocumentRepository stamps, MongoTemplate template) {
		this.documents = documents;
		this.stamps = stamps;
		this.template = template;
	}

	@Override
	public boolean isEmpty() {
		// Counted by type, not by collection: the merged store holds the other kinds too, and an
		// unfiltered count answers "no" for a cache holding nothing of its own.
		return this.documents.countByType(TransactionType.SECURITY) == 0;
	}

	@Override
	public List<ObservedTrade> cachedBefore(LocalDateTime cutoff) {
		return this.documents.findByTypeAndOccurredAtLessThanOrderByOccurredAtAscIdAsc(TransactionType.SECURITY, cutoff).stream()
				.map(MongoTradeHistoryRepository::toObserved)
				.toList();
	}

	@Override
	public List<ObservedTrade> all() {
		return this.documents.findByTypeOrderByOccurredAtAscIdAsc(TransactionType.SECURITY).stream()
				.map(MongoTradeHistoryRepository::toObserved)
				.toList();
	}

	@Override
	public void cache(List<ObservedTrade> trades, Instant at) {
		if (trades.isEmpty()) {
			return;
		}
		// A re-observed trade must not lose what a detail fetch already attached: the feed
		// carries no tax, so a plain overwrite would un-enrich the live window on every tick.
		Map<String, CachedTradeEntity> prior = new HashMap<>();
		this.documents.findByTypeAndIdIn(TransactionType.SECURITY,
						trades.stream().map(ObservedTrade::txId).toList())
				.forEach(entity -> prior.put(entity.id(), entity));
		this.documents.saveAll(trades.stream()
				.map(observed -> keepingEnrichment(toEntity(observed, at),
						prior.get(observed.txId())))
				.toList());
	}

	private static CachedTradeEntity keepingEnrichment(CachedTradeEntity fresh,
			CachedTradeEntity stored) {
		if (Objects.isNull(stored)
				|| Objects.isNull(stored.enrichedAt()) && Objects.isNull(stored.averagePrice())) {
			return fresh;
		}
		// A corrected amount or quantity means the stored tax describes a trade that no longer
		// exists as observed. Dropping the enrichment re-queues the sale for a fresh detail
		// fetch — better one repeated read than a net figure computed against the wrong gross.
		if (observationChanged(fresh, stored)) {
			// The claim "the broker restates" rests on sightings like this; keep the evidence.
			log.info("Trade {} ({}) restated: amount {} -> {}, quantity {} -> {}; "
							+ "enrichment dropped for re-fetch.",
					fresh.id(), fresh.name(), stored.amount(), fresh.amount(),
					stored.quantity(), fresh.quantity());
			return fresh;
		}
		return fresh.enriched(stored.taxTotal(), stored.capitalGainsTax(),
				stored.solidarityTax(), stored.churchTax(), stored.feeTotal(),
				stored.enrichedAt(), stored.averagePrice());
	}

	private static boolean observationChanged(CachedTradeEntity fresh, CachedTradeEntity stored) {
		return decimalChanged(fresh.amount(), stored.amount())
				|| decimalChanged(fresh.quantity(), stored.quantity());
	}

	private static boolean decimalChanged(Decimal128 fresh, Decimal128 stored) {
		if (Objects.isNull(fresh) || Objects.isNull(stored)) {
			return !Objects.equals(fresh, stored);
		}
		return fresh.bigDecimalValue().compareTo(stored.bigDecimalValue()) != 0;
	}

	@Override
	public void remove(Set<String> ids) {
		if (ids.isEmpty()) {
			return;
		}
		// Read raw: an income or cash row does not fit the trade entity.
		this.template.findAllAndRemove(Query.query(Criteria.where("_id").in(ids)), org.bson.Document.class,
						this.template.getCollectionName(CachedTradeEntity.class))
				.forEach(row -> log.info("Transaction {} ({}) was cancelled at the broker; removed.",
						row.get("_id"), row.get("name")));
	}

	@Override
	public void replaceWindow(LocalDateTime from, List<ObservedTrade> trades, Instant at,
			RetractionCheck check) {
		Map<String, CachedTradeEntity> prior = new HashMap<>();
		this.documents.findByTypeAndOccurredAtGreaterThanEqual(TransactionType.SECURITY, from)
				.forEach(entity -> prior.put(entity.id(), entity));
		// Upsert first, delete the stale rows after: a report reading concurrently sees the
		// old window, the new one, or briefly their union — never a window-sized hole.
		//
		// A crash in between leaves ghosts, not losses, and the next pass removes them.
		this.documents.saveAll(trades.stream()
				.map(observed -> keepingEnrichment(toEntity(observed, at),
						prior.get(observed.txId())))
				.toList());
		Set<String> kept = trades.stream().map(ObservedTrade::txId).collect(Collectors.toSet());
		List<String> stale = prior.keySet().stream().filter(id -> !kept.contains(id)).toList();
		// A real retraction is one trade, rarely two. A fetch that lost pages looks like the
		// window retracting wholesale, so mass removal is refused here — at the seam where the
		// delete happens — and the fresh rows stay, which the next pass reconciles.
		if (MassRetraction.isSuspect(stale.size(), prior.size())) {
			log.warn("Window replace kept {} fresh trade(s) but refused to delete {} of {} "
					+ "cached — a truncated fetch is likelier than that many retractions.",
					trades.size(), stale.size(), prior.size());
			return;
		}
		// Confirmed one at a time before deleting. Absence from this window is not absence from
		// the account: a restated timestamp moves a trade out of the fetch while it still exists,
		// and deleting it there loses it permanently, since it now sits before the window.
		//
		// One blocking call per candidate, serially. The worst case is bounded twice over: the
		// mass-delete refusal above caps candidates at half the window's rows, and a real
		// retraction is rare enough that the line below was written to be worth reading.
		List<String> gone = stale.stream().filter(check::confirmedGone).toList();
		stale.stream().filter(id -> !gone.contains(id)).forEach(id -> log.info("Trade {} ({}) is absent from the broker's window but still "
				+ "exists; kept, and its row will follow the restated timestamp.",
				id, prior.get(id).name()));
		this.documents.deleteAllById(gone);
		// Named, not counted: a removal here is a broker retraction, which is rare enough that
		// each one is worth a line — and the only proof it happened once the row is gone.
		gone.forEach(id -> log.info("Trade {} ({}) no longer exists at the broker; removed.",
				id, prior.get(id).name()));
	}

	@Override
	public Optional<Instant> lastReconciled() {
		return this.stamps.findById(ReconciliationStampEntity.STAMP)
				.map(ReconciliationStampEntity::reconciledAt);
	}

	@Override
	public void stampReconciled(Instant at) {
		this.stamps.save(new ReconciliationStampEntity(ReconciliationStampEntity.STAMP, at));
	}

	@Override
	public List<String> unenrichedSettledSales(int limit) {
		// One spelling to match, because the write path stores one: enumerating cases missed
		// "Settled", and a filter narrower than what enters the cache leaves sales counted in
		// gross P&L yet never enriched.
		return this.documents
				.findByTypeAndKindAndStatusInAndEnrichedAtIsNullOrderByOccurredAtAscIdAsc(
						TransactionType.SECURITY, Trade.Kind.SELL.name(), TERMINAL_SALE_STATUSES,
						Limit.of(limit))
				.stream()
				.map(CachedTradeEntity::id)
				.toList();
	}

	@Override
	public List<String> unpriced(int limit) {
		// `filled` as well, unlike the tax list: settlement restates an amount, not the price.
		List<String> executed = Stream.concat(TERMINAL_SALE_STATUSES.stream(), Stream.of("filled")).toList();
		Query query = Query.query(Criteria.where("type").is(TransactionType.SECURITY)
				.and("kind").in(Trade.Kind.BUY.name(), Trade.Kind.SELL.name())
				.and("status").in(executed)
				.and("cancelled").is(false)
				.and("averagePrice").is(null))
				.with(Sort.by(Sort.Direction.DESC, "occurredAt", "_id")).limit(limit);
		query.fields().include("_id");
		return this.template.find(query, org.bson.Document.class,
						this.template.getCollectionName(CachedTradeEntity.class)).stream()
				.map(trade -> trade.getString("_id"))
				.toList();
	}

	@Override
	public void price(String id, BigDecimal averagePrice, BigDecimal fee) {
		Update update = new Update().set("averagePrice", StoredDecimal.of(averagePrice));
		if (Objects.nonNull(fee)) {
			update.set("feeTotal", StoredDecimal.of(fee));
		}
		this.template.updateFirst(
				Query.query(Criteria.where("_id").is(id)
						.and("type").is(TransactionType.SECURITY)),
				update, CachedTradeEntity.class);
	}

	@Override
	public Map<String, BigDecimal> taxByTransaction() {
		// Two fields via the template, not a repository projection: Spring Data backs an
		// interface projection with the entity's own constructor, and a partial document has
		// nothing for the primitive {@code cancelled}, so every read fails.
		//
		// `type` first, and not for speed alone: the collection holds income and cash rows, and a
		// kind filter alone would rely on the vocabularies never colliding.
		Query query = Query.query(Criteria.where("type").is(TransactionType.SECURITY)
				.and("kind").is(Trade.Kind.SELL.name())
				.and("enrichedAt").ne(null));
		query.fields().include("taxTotal");
		Map<String, BigDecimal> taxes = new HashMap<>();
		this.template.find(query, org.bson.Document.class,
						this.template.getCollectionName(CachedTradeEntity.class))
				.forEach(sale -> {
					Decimal128 tax = sale.get("taxTotal", Decimal128.class);
					taxes.put(sale.getString("_id"),
							Objects.isNull(tax) ? BigDecimal.ZERO : tax.bigDecimalValue());
				});
		return taxes;
	}

	@Override
	public void enrich(String id, TaxBreakdown breakdown) {
		// One update, not a read then a whole-document write. The read-modify-write it replaces
		// also re-sent every field the detail fetch does not touch, so a sync writing the live
		// window concurrently could lose its own fresher observation to a stale copy held here.
		//
		// Unknown ids are ignored either way: updateFirst matches nothing when the trade has been
		// reconciled away since the work list was taken.
		//
		// `type` alongside the id, like every other query here. An id is not unique across kinds:
		// every extractor writes "?" for a row the feed gave no id.
		//
		// Without it this stamps a trade's four-way tax onto whatever cash row holds that
		// document.
		this.template.updateFirst(
				Query.query(Criteria.where("_id").is(id)
						.and("type").is(TransactionType.SECURITY)),
				new Update()
						.set("taxTotal", StoredDecimal.of(breakdown.taxTotal()))
						.set("capitalGainsTax", StoredDecimal.of(breakdown.capitalGainsTax()))
						.set("solidarityTax", StoredDecimal.of(breakdown.solidarityTax()))
						.set("churchTax", StoredDecimal.of(breakdown.churchTax()))
						.set("feeTotal", StoredDecimal.of(breakdown.feeTotal()))
						.set("enrichedAt", breakdown.at()),
				CachedTradeEntity.class);
	}

	private static CachedTradeEntity toEntity(ObservedTrade observed, Instant at) {
		Trade trade = observed.trade();
		return new CachedTradeEntity(observed.txId(), observed.at(), TransactionType.SECURITY,
				trade.isin(), trade.name(), trade.kind().name(), lower(observed.status()),
				observed.cancelled(), StoredDecimal.of(trade.quantity()), StoredDecimal.of(trade.amount()),
				observed.currency(), at, null, null, null, null, null, null, null);
	}

	private static ObservedTrade toObserved(CachedTradeEntity stored) {
		return new ObservedTrade(
				new Trade(stored.occurredAt().toLocalDate(), stored.isin(), stored.name(),
						Trade.Kind.valueOf(stored.kind()), StoredDecimal.read(stored.quantity()),
						StoredDecimal.read(stored.amount())),
				stored.occurredAt(), stored.id(), stored.status(), stored.cancelled(),
				stored.currency());
	}

	/** Stored lowered, the one spelling every status query matches — the feed mixes cases. */
	private static String lower(String status) {
		return Objects.isNull(status) ? null : status.toLowerCase(Locale.ROOT);
	}
}
