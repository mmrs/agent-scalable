package capital.scalable.agent.ingest.service;

import java.time.temporal.ChronoUnit;
import java.time.Instant;
import java.util.stream.Stream;
import java.util.Collections;
import java.util.Objects;
import java.util.List;
import java.time.Clock;
import java.util.Optional;

import capital.scalable.agent.ingest.entity.IngestStateEntity;
import capital.scalable.agent.ingest.model.DataStored;
import capital.scalable.agent.ingest.model.IngestDataset;
import capital.scalable.agent.ingest.repository.IngestStateRepository;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

/** Records each ingest's attempt and outcome, so every reader can say how old its data is. */
@Service
public class IngestStateService {

	private final IngestStateRepository repository;

	private final Clock clock;

	private final ApplicationEventPublisher events;

	public IngestStateService(IngestStateRepository repository, Clock clock,
			ApplicationEventPublisher events) {
		this.repository = repository;
		this.clock = clock;
		this.events = events;
	}

	public void attempted(IngestDataset dataset) {
		this.repository.save(load(dataset).attempted(this.clock.instant()));
	}

	public void succeeded(IngestDataset dataset) {
		this.repository.save(load(dataset).succeeded(this.clock.instant()));
		this.events.publishEvent(new DataStored(dataset));
	}

	public void failed(IngestDataset dataset, String error) {
		this.repository.save(load(dataset).failed(this.clock.instant(), error));
	}

	public Optional<IngestStateEntity> state(IngestDataset dataset) {
		return this.repository.findById(dataset);
	}

	/** When the oldest of these was last read from the broker, for an answer to state; "never" if one was not. */
	public String asOf(IngestDataset... datasets) {
		List<Instant> read = Stream.of(datasets).flatMap(dataset -> state(dataset).stream())
				.map(IngestStateEntity::lastSuccess).filter(Objects::nonNull).toList();
		return read.size() < datasets.length ? "never" : Collections.min(read).truncatedTo(ChronoUnit.SECONDS).toString();
	}

	private IngestStateEntity load(IngestDataset dataset) {
		return this.repository.findById(dataset).orElseGet(() -> IngestStateEntity.none(dataset));
	}
}
