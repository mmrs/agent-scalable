package capital.scalable.agent.reports.model;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/** How a report writes the day its research was stored. */
final class ReportStamps {

	private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd.MM.yyyy", Locale.ROOT);

	private ReportStamps() {
	}

	/** "20.12.2026". */
	static String day(LocalDate date) {
		return DAY.format(date);
	}
}
