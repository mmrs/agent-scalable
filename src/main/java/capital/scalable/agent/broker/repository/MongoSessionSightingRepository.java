package capital.scalable.agent.broker.repository;

import java.util.Optional;

import capital.scalable.agent.broker.entity.SessionSightingEntity;

import org.springframework.stereotype.Repository;

/** The session sightings, in MongoDB. */
@Repository
public class MongoSessionSightingRepository implements SessionSightingRepository {

	private final SessionSightingDocumentRepository documents;

	public MongoSessionSightingRepository(SessionSightingDocumentRepository documents) {
		this.documents = documents;
	}

	@Override
	public Optional<SessionSightingEntity> find(String fingerprint) {
		return this.documents.findById(fingerprint);
	}

	@Override
	public Optional<SessionSightingEntity> newest() {
		return this.documents.findFirstByOrderByFirstSeenAtDesc();
	}

	@Override
	public void save(SessionSightingEntity sighting) {
		this.documents.save(sighting);
	}
}
