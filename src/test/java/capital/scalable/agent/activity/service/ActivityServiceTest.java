package capital.scalable.agent.activity.service;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.activity.entity.ActivityEventEntity.Kind;
import capital.scalable.agent.activity.repository.ActivityEventRepository;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@DisplayName("the activity history never blocks what it records")
class ActivityServiceTest {

	@Test
	@DisplayName("a write that fails is logged and dropped, so the sign-in it describes goes on")
	void failedWriteIsDropped() {
		ActivityEventRepository events = mock(ActivityEventRepository.class);
		when(events.save(any())).thenThrow(new IllegalStateException("database out"));
		ActivityService service = new ActivityService(events,
				Clock.fixed(Instant.parse("2026-11-21T10:00:00Z"), ZoneOffset.UTC));

		assertThatCode(() -> service.record(Kind.SIGNED_IN, "Signed in on Mac · Safari", "you"))
				.doesNotThrowAnyException();
	}
}
