package capital.scalable.agent.broker.service;

import java.time.Clock;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.Set;

/**
 * Records whose read came to nothing, skipped for the rest of the day.
 *
 * <p>Without it the oldest record that can never be read holds a slot on every tick. Only for the day,
 * as a dropped connection fails good records the same way.
 */
public class DaySkips {

	private final Set<String> ids = new HashSet<>();

	private final Clock clock;

	private LocalDate day;

	public DaySkips(Clock clock) {
		this.clock = clock;
	}

	public synchronized void add(String id) {
		today().add(id);
	}

	public synchronized boolean contains(String id) {
		return today().contains(id);
	}

	public synchronized int size() {
		return today().size();
	}

	private Set<String> today() {
		LocalDate now = LocalDate.now(this.clock);
		if (!now.equals(this.day)) {
			this.day = now;
			this.ids.clear();
		}
		return this.ids;
	}
}
