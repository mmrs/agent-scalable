package capital.scalable.agent.config;

import lombok.extern.slf4j.Slf4j;

import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Says, once, which re-alert ladders are in force.
 *
 * <p>Validation refuses an empty or non-positive ladder, but deliberately not a mis-ordered one —
 * a V-shape is legitimate policy. The trade is that a typo which quietly widened a gate binds
 * fine, so the resolved values are put in the log where a wrong number can be seen.
 */
@Configuration(proxyBeanMethods = false)
@Slf4j
public class LadderConfiguration {

	@Bean
	ApplicationListener<ApplicationReadyEvent> ladderReport(AgentProperties properties) {
		return event -> {
			VerdictProperties.RealertProperties realert = properties.verdict().realert();
			AgentProperties.WatchProperties watch = properties.watch();
			log.info("Re-alert ladders: sell up {} down {}, buy up {} down {}, retrace {}% — "
					+ "watch up {} down {}, retrace {}%.",
					realert.sell().up(), realert.sell().down(),
					realert.buy().up(), realert.buy().down(), realert.runResetRetracePct(),
					watch.up(), watch.down(), watch.runResetRetracePct());
		};
	}
}
