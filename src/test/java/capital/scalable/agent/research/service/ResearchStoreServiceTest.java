package capital.scalable.agent.research.service;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.BaseIT;
import capital.scalable.agent.mcp.ReportTools;
import capital.scalable.agent.research.entity.ResearchEntity;
import capital.scalable.agent.research.model.ResearchKind;
import capital.scalable.agent.research.repository.ResearchRepository;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("research is stored with its provenance, a failure is a row of its own, and the index expires it")
class ResearchStoreServiceTest extends BaseIT {

	@Autowired
	private ResearchStoreService store;

	@Autowired
	private ResearchRepository repository;

	@Autowired
	private MongoTemplate mongo;

	@Test
	@DisplayName("findings round-trip, a failure never replaces the latest good record")
	void roundTrip() {
		this.repository.deleteAll();
		ResearchEntity ok = this.store.store(ResearchKind.PORTFOLIO,
				new ReportTools.PortfolioFindings(List.of(new ReportTools.Research("US0378331005", List.of(), null))),
				"MONITOR");
		this.store.stamp(ok, "claude", "claude-sonnet-5", "low");
		this.store.fail(ResearchKind.PORTFOLIO, "limit spent", "claude", "claude-sonnet-5", "low", "MONITOR");

		ResearchEntity latest = this.store.latest(ResearchKind.PORTFOLIO).orElseThrow();

		assertThat(latest.provider()).isEqualTo("claude");
		assertThat(this.store.read(latest, ReportTools.PortfolioFindings.class).research()).hasSize(1);
		assertThat(this.store.history(ResearchKind.PORTFOLIO)).extracting(ResearchEntity::status)
				.containsExactlyInAnyOrder("OK", "FAILED");
		assertThat(this.store.storedSince(ResearchKind.PORTFOLIO, Instant.EPOCH)).isPresent();
	}

	@Test
	@DisplayName("the producedAt field carries a TTL index")
	void ttlIndex() {
		this.repository.findAll();
		assertThat(this.mongo.indexOps(ResearchEntity.class).getIndexInfo())
				.anySatisfy(index -> assertThat(index.getName()).isEqualTo("research_ttl"));
	}
}
