package capital.scalable.agent.transactions.service;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

import org.bson.Document;
import org.bson.types.Decimal128;

import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import capital.scalable.agent.broker.entity.CachedTransaction;
import capital.scalable.agent.transactions.model.TransactionRow;

/**
 * Reads the stored transaction history for the console, every kind together, newest first.
 *
 * <p>Read-only and store-only: it reads what the trade, income and cash syncs already wrote and
 * never asks the broker for anything, so the console can list it without reaching the broker.
 */
@Service
public class TransactionBrowserService {

	/** What the console asks for; every part optional. */
	public record Filter(String kind, String flow, String search, LocalDate from, LocalDate to) {
	}

	/** One page of rows, the page it is (past the end, the last), and how many match in all. */
	public record Found(List<TransactionRow> rows, long total, int page) {
	}

	private final MongoTemplate mongo;

	public TransactionBrowserService(MongoTemplate mongo) {
		this.mongo = mongo;
	}

	/** Every kind stored, in the broker's own words, for the filter's choices. */
	public List<String> kinds() {
		return this.mongo.getCollection(CachedTransaction.COLLECTION)
				.distinct("kind", String.class).into(new ArrayList<>()).stream()
				.filter(Objects::nonNull).sorted().toList();
	}

	/**
	 * When the sync last wrote any stored transaction, or null if none carries a stamp. Each sync
	 * rewrites the rows in its window, so the newest stamp is the last sync that found any.
	 */
	public Instant lastSynced() {
		Query query = new Query(Criteria.where("lastSyncedAt").ne(null))
				.with(Sort.by(Sort.Direction.DESC, "lastSyncedAt")).limit(1);
		query.fields().include("lastSyncedAt");
		Document newest = this.mongo.findOne(query, Document.class, CachedTransaction.COLLECTION);
		Date at = Objects.isNull(newest) ? null : newest.getDate("lastSyncedAt");
		return Objects.isNull(at) ? null : at.toInstant();
	}

	/** One count and one read: the page is clamped to the last one there is. */
	public Found find(Filter filter, ZoneId zone, int page, int size) {
		Query query = new Query(criteria(filter, zone));
		long total = this.mongo.count(query, CachedTransaction.COLLECTION);
		int last = (int) Math.max(0, (total - 1) / size);
		int at = Math.clamp(page, 0, last);
		query.with(Sort.by(Sort.Direction.DESC, "occurredAt", "_id")).skip((long) at * size).limit(size);
		List<TransactionRow> rows = this.mongo.find(query, Document.class, CachedTransaction.COLLECTION)
				.stream().map(TransactionBrowserService::row).toList();
		return new Found(rows, total, at);
	}

	private static Criteria criteria(Filter filter, ZoneId zone) {
		List<Criteria> all = new ArrayList<>();
		if (StringUtils.hasText(filter.kind())) {
			all.add(Criteria.where("kind").is(filter.kind()));
		}
		// Stored signed: money in is positive, money out negative.
		if ("credit".equals(filter.flow())) {
			all.add(Criteria.where("amount").gt(new Decimal128(BigDecimal.ZERO)));
		}
		else if ("debit".equals(filter.flow())) {
			all.add(Criteria.where("amount").lt(new Decimal128(BigDecimal.ZERO)));
		}
		if (StringUtils.hasText(filter.search())) {
			Pattern text = Pattern.compile(Pattern.quote(filter.search().strip()), Pattern.CASE_INSENSITIVE);
			all.add(new Criteria().orOperator(Criteria.where("name").regex(text),
					Criteria.where("isin").regex(text), Criteria.where("relatedIsin").regex(text)));
		}
		if (Objects.nonNull(filter.from())) {
			all.add(Criteria.where("occurredAt").gte(Date.from(filter.from().atStartOfDay(zone).toInstant())));
		}
		if (Objects.nonNull(filter.to())) {
			all.add(Criteria.where("occurredAt")
					.lt(Date.from(filter.to().plusDays(1).atStartOfDay(zone).toInstant())));
		}
		return all.isEmpty() ? new Criteria() : new Criteria().andOperator(all);
	}

	private static TransactionRow row(Document document) {
		Date at = document.getDate("occurredAt");
		return new TransactionRow(Objects.toString(document.get("_id"), ""),
				Objects.isNull(at) ? null : at.toInstant(), document.getString("kind"),
				document.getString("name"),
				Objects.isNull(document.getString("isin")) ? document.getString("relatedIsin")
						: document.getString("isin"),
				decimal(document.get("quantity")), decimal(document.get("amount")),
				document.getString("currency"), document.getString("status"),
				Boolean.TRUE.equals(document.getBoolean("cancelled")),
				Objects.isNull(document.get("taxTotal")) ? decimal(document.get("taxAmount"))
						: decimal(document.get("taxTotal")),
				decimal(document.get("feeTotal")), decimal(document.get("grossAmount")),
				decimal(document.get("capitalGainsTax")), decimal(document.get("solidarityTax")),
				decimal(document.get("churchTax")));
	}

	private static BigDecimal decimal(Object value) {
		return switch (value) {
			case Decimal128 stored -> stored.bigDecimalValue();
			case Number number -> new BigDecimal(number.toString());
			case null, default -> null;
		};
	}
}
