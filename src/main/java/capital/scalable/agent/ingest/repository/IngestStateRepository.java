package capital.scalable.agent.ingest.repository;

import org.springframework.data.mongodb.repository.MongoRepository;

import capital.scalable.agent.ingest.entity.IngestStateEntity;
import capital.scalable.agent.ingest.model.IngestDataset;

/** The {@code ingest_state} collection, one document per dataset. */
public interface IngestStateRepository extends MongoRepository<IngestStateEntity, IngestDataset> {
}
