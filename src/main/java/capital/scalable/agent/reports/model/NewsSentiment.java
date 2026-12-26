package capital.scalable.agent.reports.model;

import java.util.Locale;

import org.springframework.util.StringUtils;

/** Whether a news item is good or bad for what it is about, as the model that read it judged. */
public enum NewsSentiment {

	POSITIVE("Positive", "up"), NEGATIVE("Negative", "down"), NEUTRAL("Neutral", "muted");

	private final String label;

	private final String tone;

	NewsSentiment(String label, String tone) {
		this.label = label;
		this.tone = tone;
	}

	public String label() {
		return this.label;
	}

	public String tone() {
		return this.tone;
	}

	/** Null for an item stored without one, or with a word that is none of the three: never guessed. */
	public static NewsSentiment of(String value) {
		if (!StringUtils.hasText(value)) {
			return null;
		}
		return switch (value.strip().toUpperCase(Locale.ROOT)) {
			case "POSITIVE" -> POSITIVE;
			case "NEGATIVE" -> NEGATIVE;
			case "NEUTRAL" -> NEUTRAL;
			default -> null;
		};
	}
}
