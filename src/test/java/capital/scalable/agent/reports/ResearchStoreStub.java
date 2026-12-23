package capital.scalable.agent.reports;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

import capital.scalable.agent.research.entity.ResearchEntity;
import capital.scalable.agent.research.model.ResearchKind;
import capital.scalable.agent.research.service.ResearchStoreService;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** A research store that keeps findings in memory and hands the same objects back, for unit tests. */
public final class ResearchStoreStub {

	private ResearchStoreStub() {
	}

	/** The stored entity of the last {@code store} call is returned by {@link #last}. */
	public record Stub(ResearchStoreService service, Map<String, Object> kept, ResearchEntity[] holder) {

		public ResearchEntity last() {
			return this.holder[0];
		}
	}

	public static Stub create(String day) {
		ResearchStoreService service = mock(ResearchStoreService.class);
		Map<String, Object> kept = new HashMap<>();
		ResearchEntity[] last = new ResearchEntity[1];
		when(service.store(any(ResearchKind.class), any(), any())).thenAnswer(call -> {
			ResearchEntity entity = new ResearchEntity("id-" + kept.size(), call.getArgument(0), day,
					Instant.parse(day + "T12:00:00Z"), ResearchEntity.OK, null, null, null, null, "READ-ONLY",
					call.getArgument(2), null, "{}");
			kept.put(entity.id(), call.getArgument(1));
			last[0] = entity;
			return entity;
		});
		when(service.read(any(ResearchEntity.class), any())).thenAnswer(call -> {
			ResearchEntity entity = call.getArgument(0);
			return ((Class<?>) call.getArgument(1)).cast(kept.get(entity.id()));
		});
		return new Stub(service, kept, last);
	}
}
