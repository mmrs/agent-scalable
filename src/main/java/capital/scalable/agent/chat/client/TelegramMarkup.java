package capital.scalable.agent.chat.client;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Function;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.util.StringUtils;

/**
 * Turns a model's Markdown into a Telegram message that reads well on a phone.
 *
 * <p>Telegram renders a small HTML subset and the model writes CommonMark. {@link #toHtml} converts
 * what it emits and escapes the rest — nothing passes through untouched, so a stray {@code <} can
 * neither become markup nor have the message rejected; {@link #toPlainText} is the fallback if it is.
 *
 * <p>{@code UNIX_LINES} and {@code UNICODE_CHARACTER_CLASS} are deliberate: Java counts more
 * characters as line terminators than Python and fewer as word characters, so the defaults diverge on
 * exactly what a portfolio answer contains — accented names and emoji-led lines.
 */
public final class TelegramMarkup {

	private static final int FLAGS = Pattern.UNIX_LINES | Pattern.UNICODE_CHARACTER_CLASS;

	private static final Pattern MD_FENCE =
			Pattern.compile("```[a-zA-Z0-9_+-]*\n?(.*?)```", FLAGS | Pattern.DOTALL);

	private static final Pattern MD_INLINE_CODE = Pattern.compile("`([^`\n]+)`", FLAGS);

	private static final Pattern MD_LINK =
			Pattern.compile("\\[([^\\]]+)\\]\\((https?://[^)\\s]+)\\)", FLAGS);

	private static final Pattern MD_BOLD =
			Pattern.compile("(\\*\\*|__)(.+?)\\1", FLAGS | Pattern.DOTALL);

	private static final Pattern MD_ITALIC = Pattern.compile(
			"(?<![\\w*_])[*_](?=\\S)(.+?)(?<=\\S)[*_](?![\\w*_])", FLAGS | Pattern.DOTALL);

	private static final Pattern MD_HEADING =
			Pattern.compile("(?m)^\\s{0,3}#{1,6}\\s+", FLAGS);

	private static final Pattern MD_HEADING_LINE =
			Pattern.compile("(?m)^\\s{0,3}#{1,6}\\s+(.+?)\\s*$", FLAGS);

	private static final Pattern MD_BULLET = Pattern.compile("(?m)^(\\s*)[-*+]\\s+", FLAGS);

	private static final Pattern MD_QUOTE = Pattern.compile("(?m)^\\s{0,3}>\\s?", FLAGS);

	private static final Pattern MD_RULE =
			Pattern.compile("(?m)^\\s{0,3}([-*_])(?:\\s*\\1){2,}\\s*$", FLAGS);

	/**
	 * A mode badge the model wrote for itself, which the bot prepends a checked version of anyway.
	 *
	 * <p>Matches only a line of pure badge vocabulary. An earlier version matched any line merely
	 * starting with one of these words and ate real answers — "Monitor means the agent only
	 * suggests; it never trades" begins with a badge word and is not a badge.
	 */
	private static final String MODE_WORD =
			"(?:read[-\\s]?only|read[-\\s]?write|monitor|auto[-\\s]?trade|not logged in|unknown)";

	private static final String BADGE_FILLER = "[\\s·|,:\\-–—✅⚠️⛔🔐🤖🧠🧪*_`]*";

	private static final Pattern LEADING_MODE = Pattern.compile(
			"^" + BADGE_FILLER + "(?:mode|session|agent)?" + BADGE_FILLER
					+ MODE_WORD + "(?:" + BADGE_FILLER + "(?:mode|session|agent)?" + BADGE_FILLER
					+ MODE_WORD + ")*" + BADGE_FILLER + "(?:\n+|$)",
			FLAGS | Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

	private static final Pattern SLOT = Pattern.compile("\0(\\d+)\0", FLAGS);

	private static final Pattern ANCHOR =
			Pattern.compile("<a href=\"([^\"]+)\">(.*?)</a>", FLAGS | Pattern.DOTALL);

	private static final Pattern TELEGRAM_TAG =
			Pattern.compile("</?(?:b|strong|i|em|u|s|code|pre|blockquote)>", FLAGS);

	private static final Pattern TRAILING_SPACE = Pattern.compile("[ \t]+(\n)", FLAGS);

	private static final Pattern BLANK_RUN = Pattern.compile("\n{3,}", FLAGS);

	private static final Pattern MODEL_DATE = Pattern.compile("^\\d{8}$");

	private static final Pattern ENTITY = Pattern.compile("&(#[0-9]+|#[xX][0-9a-fA-F]+|[a-zA-Z]+);");

	/**
	 * Telegram has no horizontal rule, so the header draws its own. Sixteen characters: long enough
	 * to read as a separator, short of the header's longest line so it never wraps on a narrow
	 * phone.
	 */
	public static final String RULE = "─".repeat(16);

	private TelegramMarkup() {
	}

	/** Drop a mode badge the model put at the top of its own answer. */
	public static String stripModeLine(String text) {
		if (!StringUtils.hasLength(text)) {
			return text;
		}
		String current = text;
		String previous = null;
		while (!current.equals(previous)) {   // at most a badge and a subtitle
			previous = current;
			current = LEADING_MODE.matcher(current).replaceFirst("");
		}
		return stripLeading(current);
	}

	/** Translate the model's Markdown into the HTML subset Telegram renders. */
	public static String toHtml(String text) {
		if (!StringUtils.hasLength(text)) {
			return text;
		}
		List<String> slots = new ArrayList<>();

		// Code first: its contents must survive every rule below untouched.
		String result = replace(MD_FENCE, text, match -> stash(slots, "pre", match.group(1)));
		result = replace(MD_INLINE_CODE, result, match -> stash(slots, "code", match.group(1)));

		result = escape(result);

		result = replace(MD_RULE, result, match -> "");
		result = replace(MD_HEADING_LINE, result,
				match -> "<b>" + replace(MD_BOLD, match.group(1), bold -> bold.group(2)) + "</b>");
		result = replace(MD_HEADING, result, match -> "");   // a heading marker with no text
		// The URL lands inside an attribute, so it needs the quote escaping the body text does
		// not: a `"` in a query string would close href early and make Telegram reject the whole
		// message. Only quotes — &, < and > were escaped above, and escaping again double-encodes.
		result = replace(MD_LINK, result, match ->
				"<a href=\"" + match.group(2).replace("\"", "&quot;") + "\">"
						+ match.group(1) + "</a>");
		result = replace(MD_BOLD, result, match -> "<b>" + match.group(2) + "</b>");
		// Before italic: a `* ` bullet is not emphasis.
		result = replace(MD_BULLET, result, match -> match.group(1) + "• ");
		result = replace(MD_ITALIC, result, match -> "<i>" + match.group(1) + "</i>");
		result = replace(MD_QUOTE, result, match -> "");

		result = replace(SLOT, result, match -> slots.get(Integer.parseInt(match.group(1))));
		return tidy(result);
	}

	/** Flatten Markdown into clean plain text — the fallback when HTML is refused. */
	public static String toPlainText(String text) {
		if (!StringUtils.hasLength(text)) {
			return text;
		}
		String result = replace(MD_FENCE, text, match -> match.group(1));
		result = replace(MD_LINK, result, match -> match.group(1) + " (" + match.group(2) + ")");
		result = replace(MD_BOLD, result, match -> match.group(2));
		result = replace(MD_ITALIC, result, match -> match.group(1));
		result = replace(MD_INLINE_CODE, result, match -> match.group(1));
		result = replace(MD_HEADING, result, match -> "");
		result = replace(MD_BULLET, result, match -> match.group(1) + "• ");
		result = replace(MD_QUOTE, result, match -> "");
		result = result.replace("**", "").replace("```", "");   // sweep any leftovers
		return tidy(result);
	}

	/**
	 * Strip the tags {@link #toHtml} produced, keeping link URLs visible.
	 *
	 * <p>Used for the plain-text retry and for the audit log, which records what was actually sent
	 * rather than what the model wrote.
	 */
	public static String htmlToPlain(String text) {
		if (!StringUtils.hasLength(text)) {
			return text;
		}
		String result = replace(ANCHOR, text,
				match -> match.group(2) + " (" + match.group(1) + ")");
		result = replace(TELEGRAM_TAG, result, match -> "");
		return tidy(unescape(result));
	}

	/**
	 * A phone-sized name: {@code claude-haiku-4-5-20251001} becomes {@code Haiku 4.5}, and
	 * {@code gemini-3.8-flash} becomes {@code Gemini 3.8 Flash}.
	 *
	 * <p>An id of no recognised family is shown exactly as configured. Guessing at one would put
	 * a name on the reply that nothing in the configuration says.
	 */
	public static String modelLabel(String model) {
		String raw = Objects.isNull(model) ? "" : model.strip();
		if (raw.isEmpty()) {
			return "unknown";
		}
		if (raw.toLowerCase(Locale.ROOT).startsWith("gemini-")) {
			return geminiLabel(raw);
		}
		if (!raw.toLowerCase(Locale.ROOT).startsWith("claude-")) {
			return raw;
		}
		String[] segments = raw.split("-", -1);
		List<String> parts = new ArrayList<>();
		for (int i = 1; i < segments.length; i++) {
			if (!segments[i].isEmpty() && !MODEL_DATE.matcher(segments[i]).find()) {
				parts.add(segments[i]);
			}
		}
		if (parts.isEmpty()) {
			return raw;
		}
		String head = capitalise(parts.get(0));
		List<String> rest = parts.subList(1, parts.size());
		if (!rest.isEmpty() && rest.stream().allMatch(TelegramMarkup::isDigits)) {
			return head + " " + String.join(".", rest);
		}
		StringBuilder joined = new StringBuilder(head);
		for (String part : rest) {
			joined.append(' ').append(part);
		}
		return joined.toString();
	}

	/** The family name, the version, then the tier: {@code gemini-2-5-pro} is {@code Gemini 2.5 Pro}. */
	private static String geminiLabel(String raw) {
		List<String> version = new ArrayList<>();
		List<String> tier = new ArrayList<>();
		// The version leads: once a word has appeared, a later numeric segment is a build or a
		// date, not another digit of the version.
		//
		// `gemini-3.8-flash-preview-11-2025` read every number as version and rendered
		// "Gemini 3.8.11.2025 Flash Preview" — a model that does not exist, in the block whose
		// whole job is naming the one that answered.
		for (String part : raw.substring("gemini-".length()).split("-", -1)) {
			if (part.isEmpty()) {
				continue;
			}
			if (tier.isEmpty() && part.chars().allMatch(c -> Character.isDigit(c) || c == '.')) {
				version.add(part);
			}
			else if (!part.chars().allMatch(Character::isDigit)) {
				tier.add(capitalise(part));
			}
		}
		if (version.isEmpty() && tier.isEmpty()) {
			return raw;
		}
		StringBuilder label = new StringBuilder("Gemini");
		if (!version.isEmpty()) {
			label.append(' ').append(String.join(".", version));
		}
		for (String word : tier) {
			label.append(' ').append(word);
		}
		return label.toString();
	}

	private static String stash(List<String> slots, String tag, String body) {
		slots.add("<" + tag + ">" + escape(stripNewlines(body)) + "</" + tag + ">");
		return "\0" + (slots.size() - 1) + "\0";
	}

	/** Escapes the three characters that can change how Telegram parses a message, and no more. */
	private static String escape(String text) {
		return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
	}

	/**
	 * Reverses {@link #escape} plus the quote form the link writer emits.
	 *
	 * <p>Only entities this class can produce, plus numeric references, because the only text
	 * passed here is text this class wrote.
	 */
	private static String unescape(String text) {
		return replace(ENTITY, text, match -> {
			String name = match.group(1);
			if (name.startsWith("#")) {
				try {
					int code = name.charAt(1) == 'x' || name.charAt(1) == 'X'
							? Integer.parseInt(name.substring(2), 16)
							: Integer.parseInt(name.substring(1));
					return Character.isValidCodePoint(code) ? Character.toString(code)
							: match.group(0);
				}
				catch (NumberFormatException ex) {
					return match.group(0);
				}
			}
			return switch (name.toLowerCase(Locale.ROOT)) {
				case "amp" -> "&";
				case "lt" -> "<";
				case "gt" -> ">";
				case "quot" -> "\"";
				case "apos" -> "'";
				case "nbsp" -> " ";
				default -> match.group(0);
			};
		});
	}

	/** Collapse the blank-line runs Markdown leaves behind; phones have no room. */
	private static String tidy(String text) {
		String result = replace(TRAILING_SPACE, text, match -> match.group(1));
		result = replace(BLANK_RUN, result, match -> "\n\n");
		return result.strip();
	}

	/**
	 * {@code Matcher.replaceAll} with a callback, without the replacement string's own escaping.
	 *
	 * <p>A literal {@code $} in a portfolio answer is common — dollar figures, a shell snippet —
	 * and would otherwise be read as a group reference and either vanish or throw.
	 */
	private static String replace(Pattern pattern, String text,
			Function<MatchResult, String> replacement) {
		Matcher matcher = pattern.matcher(text);
		StringBuilder out = new StringBuilder();
		while (matcher.find()) {
			matcher.appendReplacement(out, Matcher.quoteReplacement(replacement.apply(matcher)));
		}
		matcher.appendTail(out);
		return out.toString();
	}

	private static String stripNewlines(String text) {
		int start = 0;
		int end = text.length();
		while (start < end && text.charAt(start) == '\n') {
			start++;
		}
		while (end > start && text.charAt(end - 1) == '\n') {
			end--;
		}
		return text.substring(start, end);
	}

	private static String stripLeading(String text) {
		int start = 0;
		while (start < text.length() && Character.isWhitespace(text.charAt(start))) {
			start++;
		}
		return text.substring(start);
	}

	private static String capitalise(String word) {
		if (word.isEmpty()) {
			return word;
		}
		return Character.toUpperCase(word.charAt(0))
				+ word.substring(1).toLowerCase(Locale.ROOT);
	}

	private static boolean isDigits(String text) {
		if (text.isEmpty()) {
			return false;
		}
		for (int i = 0; i < text.length(); i++) {
			if (!Character.isDigit(text.charAt(i))) {
				return false;
			}
		}
		return true;
	}
}
