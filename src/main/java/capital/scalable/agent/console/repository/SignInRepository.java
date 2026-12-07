package capital.scalable.agent.console.repository;

import java.time.Instant;
import java.util.List;

import capital.scalable.agent.console.entity.SignInEntity;

import org.springframework.data.mongodb.repository.MongoRepository;
import org.springframework.data.mongodb.repository.Query;
import org.springframework.data.mongodb.repository.Update;

/** The {@code console_sign_ins} collection. */
public interface SignInRepository extends MongoRepository<SignInEntity, String> {

	List<SignInEntity> findByUsernameOrderByStartedAtDesc(String username);

	void deleteByUsername(String username);

	/**
	 * Rotates a token only if it is still the one that was presented, so of two requests carrying
	 * the same token exactly one rotates; the other changes nothing.
	 *
	 * @return 1 when this call rotated it, 0 when another got there first
	 */
	@Query("{ '_id': ?0, 'tokenHash': ?1 }")
	@Update("{ '$set': { 'tokenHash': ?2, 'previousTokenHash': ?1, 'lastUsedAt': ?3 } }")
	long rotate(String series, String presentedHash, String nextHash, Instant at);

	/**
	 * Replaces a token the browser never received, only if the sign-in is still exactly as it was
	 * read: the replaced token presented, and the current one it never saw still in place. Of two
	 * requests recovering at once, one wins and the other leaves its cookie in force.
	 *
	 * @return 1 when this call recovered it, 0 when another got there first
	 */
	@Query("{ '_id': ?0, 'previousTokenHash': ?1, 'tokenHash': ?2 }")
	@Update("{ '$set': { 'tokenHash': ?3, 'lastUsedAt': ?4 } }")
	long recover(String series, String presentedHash, String currentHash, String nextHash, Instant at);
}
