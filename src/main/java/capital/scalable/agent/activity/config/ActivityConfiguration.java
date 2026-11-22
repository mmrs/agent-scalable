package capital.scalable.agent.activity.config;

import java.time.Clock;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import capital.scalable.agent.activity.repository.ActivityEventRepository;
import capital.scalable.agent.activity.service.ActivityService;

/** The account's activity history, read by the console's Activity page. */
@Configuration
public class ActivityConfiguration {

	@Bean
	ActivityService activityService(ActivityEventRepository events, Clock clock) {
		return new ActivityService(events, clock);
	}
}
