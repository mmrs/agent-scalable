package capital.scalable.agent.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.mongodb.config.EnableMongoAuditing;

/**
 * Turns on {@code @CreatedDate} and {@code @LastModifiedDate}.
 *
 * <p>Boot enables Mongo auditing for nothing by default — unlike JPA — so without this annotation no
 * {@code AuditingEntityCallback} is registered and the entities' timestamp annotations are inert. They
 * were, briefly: this arrived with an {@code AuditorAware} recording who wrote a row, and removing that
 * (the source of a change travels explicitly, on the change itself) took the enabling annotation with
 * it, turning "the callback never fires on this path" into "there is no callback".
 *
 * <p>A class holding one annotation and nothing else, deliberately. There is no field for it to fill
 * in and no ThreadLocal behind it; asserted by {@code InstrumentAuditingTest}, because a timestamp that
 * is quietly null looks exactly like one that has not been written to yet.
 *
 * <p>Conditional with the client: enabling auditing needs a mapping context, so with no database
 * configured this would fail the context rather than do nothing.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnExpression("!'${spring.mongodb.uri:}'.isEmpty()")
@EnableMongoAuditing
public class MongoAuditingConfiguration {
}
