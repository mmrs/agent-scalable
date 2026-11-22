package capital.scalable.agent.config;

/**
 * What a report filename pattern names: its literal text, and the folder a kind's reports sit in.
 *
 * <p>Here rather than in the archive so the settings record can check a pattern without reaching
 * into the reports package; the archive uses the same methods, so the check and the write agree.
 */
public final class ReportFilenames {

	/** The folder the settings sync writes its dated copies to, beside the reports. */
	public static final String SETTINGS_FOLDER = "Settings";

	private ReportFilenames() {
	}

	/** The pattern's literal without its leading separator and extension. */
	public static String folderName(String pattern) {
		String name = literalOf(pattern).replaceFirst("^[-\\s]+", "");
		int dot = name.lastIndexOf('.');
		return (dot > 0 ? name.substring(0, dot) : name).strip();
	}

	/** The quoted literal inside a pattern, which is what names the report kind. */
	public static String literalOf(String pattern) {
		StringBuilder literal = new StringBuilder();
		boolean inside = false;
		for (int i = 0; i < pattern.length(); i++) {
			char character = pattern.charAt(i);
			if (character == '\'') {
				// Two quotes in a row are an escaped apostrophe, not a delimiter.
				if (inside && i + 1 < pattern.length() && pattern.charAt(i + 1) == '\'') {
					literal.append('\'');
					i++;
					continue;
				}
				inside = !inside;
				continue;
			}
			if (inside) {
				literal.append(character);
			}
		}
		return literal.toString().strip();
	}
}
