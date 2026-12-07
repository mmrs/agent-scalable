package capital.scalable.agent.migration;

import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.MongoBackedIT;
import capital.scalable.agent.portfolio.entity.AccountValueEntity;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("M038 drops lifetime_pnl only once the account value history holds the days")
class M038DropLifetimePnlTest extends MongoBackedIT {

	@Autowired
	private MongoTemplate mongo;

	@BeforeEach
	void wipe() {
		this.mongo.getDb().drop();
	}

	@Test
	@DisplayName("drops it once the history holds a day")
	void dropsWhenTheHistoryHoldsDays() {
		this.mongo.getCollection("lifetime_pnl").insertOne(new Document("day", "2026-08-01"));
		this.mongo.getCollection(AccountValueEntity.COLLECTION).insertOne(new Document("_id", "2026-08-02/OBSERVED"));

		new M038DropLifetimePnl(this.mongo).drop();

		assertThat(this.mongo.getDb().listCollectionNames()).doesNotContain("lifetime_pnl");
	}

	@Test
	@DisplayName("refuses while it holds a day and the history is empty")
	void refusesWhenTheHistoryIsEmpty() {
		this.mongo.getCollection("lifetime_pnl").insertOne(new Document("day", "2026-08-01"));

		assertThatThrownBy(() -> new M038DropLifetimePnl(this.mongo).drop())
				.isInstanceOf(IllegalStateException.class).hasMessageContaining("refuses");
		assertThat(this.mongo.getCollection("lifetime_pnl").countDocuments()).isEqualTo(1);
	}

	@Test
	@DisplayName("an absent or empty lifetime_pnl is no obstacle")
	void absentIsFine() {
		new M038DropLifetimePnl(this.mongo).drop();

		assertThat(this.mongo.getDb().listCollectionNames()).doesNotContain("lifetime_pnl");
	}
}
