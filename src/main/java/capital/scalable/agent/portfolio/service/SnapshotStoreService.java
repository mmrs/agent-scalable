package capital.scalable.agent.portfolio.service;

import capital.scalable.agent.platform.model.StoredDecimal;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import capital.scalable.agent.engine.model.Holding;
import capital.scalable.agent.engine.model.WatchItem;
import capital.scalable.agent.portfolio.entity.PortfolioSnapshotEntity;
import capital.scalable.agent.portfolio.entity.PortfolioSnapshotEntity.HeldLine;
import capital.scalable.agent.portfolio.entity.PortfolioSnapshotEntity.WatchedLine;
import capital.scalable.agent.portfolio.model.StoredSnapshot;
import capital.scalable.agent.portfolio.repository.PortfolioSnapshotRepository;

import org.springframework.stereotype.Service;

/** The stored portfolio read: the ingest replaces it, every reader takes it from here. */
@Service
public class SnapshotStoreService {

	private final PortfolioSnapshotRepository repository;

	public SnapshotStoreService(PortfolioSnapshotRepository repository) {
		this.repository = repository;
	}

	public void replace(StoredSnapshot snapshot) {
		this.repository.save(new PortfolioSnapshotEntity(PortfolioSnapshotEntity.CURRENT, snapshot.observedAt(),
				snapshot.currency(), snapshot.holdings().stream().map(SnapshotStoreService::line).toList(),
				snapshot.watchlist().stream().map(SnapshotStoreService::line).toList(),
				StoredDecimal.of(snapshot.total()), StoredDecimal.of(snapshot.cash()), snapshot.unpricedIsins(), snapshot.issues(),
				snapshot.brokerCalls()));
	}

	public Optional<StoredSnapshot> latest() {
		return this.repository.findById(PortfolioSnapshotEntity.CURRENT).map(SnapshotStoreService::domain);
	}

	private static StoredSnapshot domain(PortfolioSnapshotEntity stored) {
		return new StoredSnapshot(stored.observedAt(), stored.currency(),
				orEmpty(stored.holdings()).stream().map(SnapshotStoreService::holding).toList(),
				orEmpty(stored.watchlist()).stream().map(SnapshotStoreService::watched).toList(),
				StoredDecimal.read(stored.total()), StoredDecimal.read(stored.cash()), orEmpty(stored.unpricedIsins()), orEmpty(stored.issues()),
				stored.brokerCalls());
	}

	private static HeldLine line(Holding h) {
		return new HeldLine(h.isin(), h.name(), h.ticker(), StoredDecimal.of(h.quantity()), StoredDecimal.of(h.price()),
				StoredDecimal.of(h.averageCost()), h.currency(), StoredDecimal.of(h.previousClose()), StoredDecimal.of(h.reportedValue()),
				h.staleQuote());
	}

	private static WatchedLine line(WatchItem w) {
		return new WatchedLine(w.isin(), w.name(), w.ticker(), StoredDecimal.of(w.price()), w.currency(), w.staleQuote(),
				StoredDecimal.of(w.previousClose()));
	}

	private static Holding holding(HeldLine l) {
		return new Holding(l.isin(), l.name(), l.ticker(), StoredDecimal.read(l.quantity()), StoredDecimal.read(l.price()), StoredDecimal.read(l.averageCost()),
				l.currency(), StoredDecimal.read(l.previousClose()), StoredDecimal.read(l.reportedValue()), l.staleQuote());
	}

	private static WatchItem watched(WatchedLine l) {
		return new WatchItem(l.isin(), l.name(), l.ticker(), StoredDecimal.read(l.price()), l.currency(), l.staleQuote(),
				StoredDecimal.read(l.previousClose()));
	}

	private static <T> List<T> orEmpty(List<T> list) {
		return Objects.isNull(list) ? List.of() : list;
	}
}
