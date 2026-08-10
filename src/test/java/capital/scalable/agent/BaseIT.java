package capital.scalable.agent;

import org.springframework.boot.test.context.SpringBootTest;

/**
 * The base every test that needs a Spring context extends.
 *
 * <p>Twenty-two tests were each declaring the same four properties by hand, and the duplication was
 * not merely untidy — it is how the dangerous setting spread. Four of them carry
 * {@code agent.monitor.enabled=true}, three only because they want the schedule *bean* to exist,
 * and each inherited a live one-minute timer over fixture holdings as a side effect nobody chose.
 * On 2026-08-09 those timers delivered seven real Telegram alerts to a real phone.
 *
 * <p>What this class fixes is the default. A new context test now starts safe without its author
 * knowing why any of it matters, and a test that genuinely needs a running monitor has to say so
 * explicitly, which makes it visible in review.
 *
 * <p><b>Deliberately not here:</b> the credentials. Those are neutralised in
 * {@code src/test/resources/application-test.yaml}, which is the default profile for anything on
 * the test classpath because {@code application.properties} there overrides
 * {@code spring.profiles.default}. That covers an IDE run as well, which a base class cannot —
 * a test that forgets to extend this one is still unable to reach a real account.
 *
 * <p>Context caching keys on the merged configuration, so every subclass that adds nothing shares
 * one context. A subclass that overrides a property gets its own, which is the cost of needing
 * something different and is worth paying knowingly.
 */
@SpringBootTest(
		classes = AgentServerApplication.class,
		webEnvironment = SpringBootTest.WebEnvironment.MOCK,
		properties = {
				"agent.security.token=test-token-that-is-long-enough-32ch",

				// Off unless a test asks for it. This is the line that would have prevented the
				// incident: three of the four contexts that had it on did not want a timer.
				"agent.monitor.enabled=false",

				// No `sc` process is ever created with this set, so no test can reach the broker
				// even if it reaches for it.
				"agent.broker.fixtures=tests/fixtures",

				// The database is excluded rather than pointed somewhere harmless: a test that
				// needs persistence should say so and get its own context.
				"spring.autoconfigure.exclude="
						+ "org.springframework.boot.mongodb.autoconfigure.MongoAutoConfiguration,"
						+ "org.springframework.boot.data.mongodb.autoconfigure.DataMongoAutoConfiguration",
		})
public abstract class BaseIT {
}
