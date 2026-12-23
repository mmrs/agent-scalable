package capital.scalable.agent.usage;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.BaseIT;
import capital.scalable.agent.mcp.PortfolioTools;
import capital.scalable.agent.mcp.UsageTools;

import org.springframework.beans.factory.annotation.Autowired;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The tally was built, tested and never called — {@code usage_today} reported zero whatever
 * the agent did. A counter that always reads zero is worse than none: it looks like an answer.
 */
class UsageIsRecordedTest extends BaseIT {

	@Autowired
	private PortfolioTools portfolio;

	@Autowired
	private UsageTools usage;

	@Test
	@DisplayName("a broker read is counted")
	void brokerReadsAreCounted() {
		long before = this.usage.getUsageToday().brokerCalls();

		ingestFixtures();

		assertThat(this.usage.getUsageToday().brokerCalls())
				.as("broker calls were not counted — the tally is decorative")
				.isGreaterThan(before);
	}

	@Test
	@DisplayName("counting happens at the chokepoint, so every read is included")
	void everyReadIsCounted() {
		// A snapshot ingest makes several broker calls: holdings, overview, cash breakdown, watchlist.
		// Counting at the client rather than at call sites is what makes that automatic.
		long before = this.usage.getUsageToday().brokerCalls();

		ingestFixtures();

		assertThat(this.usage.getUsageToday().brokerCalls() - before)
				.as("only one call counted; the tally is probably wired at one call site")
				.isGreaterThan(1);
	}

	@Test
	@DisplayName("a status read is answered from the store and costs no broker call")
	void statusReadIsFree() {
		ingestFixtures();
		long before = this.usage.getUsageToday().brokerCalls();

		this.portfolio.getPortfolioStatus();

		assertThat(this.usage.getUsageToday().brokerCalls()).isEqualTo(before);
	}

	@Test
	@DisplayName("the total is the sum of the kinds")
	void totalIsConsistent() {
		this.portfolio.getPortfolioStatus();
		UsageTools.UsageToday today = this.usage.getUsageToday();

		assertThat(today.total())
				.isEqualTo(today.brokerCalls() + today.modelCalls() + today.httpCalls());
	}

	@Test
	@DisplayName("the tally names the day it is reporting")
	void reportsTheDay() {
		assertThat(this.usage.getUsageToday().day()).isNotBlank();
	}
}
