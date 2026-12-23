package capital.scalable.agent.chat.client;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;


/**
 * Talks to Telegram: sends a message, and waits for one.
 *
 * <p>The bot token is part of the URL path, not a header, so any message built from the request
 * URI would publish a credential that grants full control of the bot. Every failure here names
 * the method — {@code sendMessage}, {@code getUpdates} — and never the URI.
 *
 * <p>The read timeout deliberately outlives Telegram's own long-poll window. A socket that gives
 * up first turns every poll into a timeout, which looks like an outage and hides real ones.
 */
public class TelegramClient {

	private static final String BASE = "https://api.telegram.org/bot";

	/** Where requests go. Overridable so a test can exercise the request path without
	 * calling Telegram — the suite previously reached the real API on every run, and
	 * relied on those calls failing. */
	private final String base;

	private static final ObjectMapper MAPPER = new ObjectMapper();

	/** Telegram rejects a single message longer than this outright. */
	static final int MAX_MESSAGE_LENGTH = 4096;

	/** One inbound message, reduced to what the agent acts on. */
	public record Update(long updateId, String chatId, String text) {
	}

	private final String token;

	private final HttpClient http;

	/**
	 * Client-side slack over the server-side long poll, so the wait itself never reads as a failure.
	 * Protocol margin rather than a tunable: it tracks {@code getUpdates}, not a user preference.
	 */
	private static final Duration POLL_MARGIN = Duration.ofSeconds(15);

	/** The same slack on the connect, which is established before the poll begins. */
	private static final Duration CONNECT_MARGIN = Duration.ofSeconds(10);

	private final Duration longPoll;

	private final Duration reply;

	private Consumer<String> usage = name -> { };

	public TelegramClient(String token, Duration longPoll) {
		this(token, longPoll, longPoll.plus(POLL_MARGIN), BASE);
	}

	public TelegramClient(String token, Duration longPoll, Duration reply) {
		this(token, longPoll, reply, BASE);
	}

	TelegramClient(String token, Duration longPoll, String base) {
		this(token, longPoll, longPoll.plus(POLL_MARGIN), base);
	}

	/** No retries unless asked for: a caller that has not chosen a policy gets the old behaviour. */
	TelegramClient(String token, Duration longPoll, Duration reply, String base) {
		this.base = base;
		this.token = Objects.isNull(token) ? "" : token.strip();
		this.longPoll = longPoll;
		this.reply = reply;
		this.http = HttpClient.newBuilder()
				// Outlive the server-side long poll, or every wait reads as a failure.
				.connectTimeout(longPoll.plus(CONNECT_MARGIN))
				.build();
	}

	/**
	 * Only {@code getUpdates} waits out the server-side long poll; everything else is a plain
	 * request-response and gets the configured reply timeout. One timeout for both left
	 * {@code agent.chat.reply-timeout} bound but unread, and held a wedged send 4.5× longer than set.
	 */
	Duration timeoutFor(String method) {
		if ("getUpdates".equals(method)) {
			return this.longPoll.plus(POLL_MARGIN);
		}
		return this.reply;
	}

	/** Attach a tally. Optional. */
	public void recordUsageWith(Consumer<String> usage) {
		this.usage = usage;
	}

	public boolean isConfigured() {
		return !this.token.isEmpty();
	}

	/**
	 * Sends {@code text}, split across as many messages as the length limit requires.
	 *
	 * <p>Without splitting, anything over the limit is rejected in full — so a long answer does not
	 * arrive truncated, it does not arrive at all, and the failure looks like a network problem.
	 */
	public void sendMessage(String chatId, String text) {
		send(chatId, text, "");
	}

	/**
	 * Sends {@code text} under a parse mode, reporting exactly what arrived.
	 *
	 * <p>The ids matter for two reasons that both concern the user rather than the protocol: a
	 * reply that expires can only be deleted by id, and a send that fails half-way must be retried
	 * from where it stopped. Retrying the whole answer would deliver the first half twice.
	 *
	 * @param parseMode {@code HTML}, or empty to send the text exactly as given
	 * @return the id of every message actually delivered, in order
	 * @throws PartialSendException when some parts arrived and some did not
	 */
	public List<Long> send(String chatId, String text, String parseMode) {
		boolean html = "HTML".equalsIgnoreCase(parseMode);
		List<String> parts = html ? chunkHtml(text, MAX_MESSAGE_LENGTH)
				: chunk(text, MAX_MESSAGE_LENGTH);
		List<Long> ids = new ArrayList<>();
		for (int index = 0; index < parts.size(); index++) {
			ObjectNode body = MAPPER.createObjectNode()
					.put("chat_id", chatId)
					.put("text", parts.get(index))
					.put("disable_web_page_preview", true);
			if (!parseMode.isEmpty()) {
				body.put("parse_mode", parseMode);
			}
			try {
				JsonNode result = call("sendMessage", body.toString());
				JsonNode id = Objects.isNull(result) ? null : result.get("message_id");
				if (Objects.nonNull(id) && id.isIntegralNumber()) {
					ids.add(id.asLong());
				}
			}
			catch (TelegramException ex) {
				throw new PartialSendException(ex.getMessage(), ex.errorCode(), List.copyOf(ids),
						String.join("\n", parts.subList(index, parts.size())), ex);
			}
		}
		return List.copyOf(ids);
	}

	/**
	 * Removes one message this bot sent.
	 *
	 * <p>Telegram permits this for the bot's own outgoing messages only, and only for 48 hours —
	 * so the user's question always stays, whatever the expiry window says. That asymmetry is
	 * Telegram's, and the setting's documentation states it rather than implying otherwise.
	 */
	public void deleteMessage(String chatId, long messageId) {
		call("deleteMessage", MAPPER.createObjectNode()
				.put("chat_id", chatId)
				.put("message_id", messageId)
				.toString());
	}

	/**
	 * Splits at a line break where possible, so a table or a list is not cut mid-row.
	 *
	 * <p>A hard split is the fallback rather than the rule: breaking inside a number turns one
	 * figure into two that both look plausible.
	 */
	static List<String> chunk(String text, int limit) {
		String remaining = Objects.isNull(text) ? "" : text;
		if (remaining.length() <= limit) {
			return List.of(remaining);
		}
		List<String> pieces = new ArrayList<>();
		while (remaining.length() > limit) {
			int cut = remaining.lastIndexOf('\n', limit);
			if (cut <= 0) {
				cut = limit;   // one very long line; split it rather than fail to send
			}
			pieces.add(remaining.substring(0, cut));
			remaining = remaining.substring(cut).stripLeading();
		}
		if (!remaining.isEmpty()) {
			pieces.add(remaining);
		}
		return List.copyOf(pieces);
	}

	private static final Pattern TAG =
			Pattern.compile("<(/?)([a-zA-Z][a-zA-Z0-9-]*)([^>]*)>");

	private static final Pattern TRAILING_ENTITY =
			Pattern.compile("&[#a-zA-Z0-9]*;?$");

	/** Room reserved in each part for the tags a cut has to close and reopen. */
	private static final int REOPEN_BUDGET = 96;

	/**
	 * Splits HTML into parts Telegram will each accept on its own.
	 *
	 * <p>Unlike {@link #chunk}, never cuts inside a tag or an entity, and closes then reopens any span
	 * crossing the boundary. Telegram parses each message independently, so half a {@code <b>} is not a
	 * formatting glitch — the message is rejected outright and the user never receives the second half.
	 */
	static List<String> chunkHtml(String text, int limit) {
		String remaining = Objects.isNull(text) ? "" : text;
		if (remaining.length() <= limit) {
			return List.of(remaining);
		}
		List<String> parts = new ArrayList<>();
		String prefix = "";                 // tags reopened from the previous cut
		while (true) {
			String body = prefix + remaining;
			if (body.length() <= limit) {
				parts.add(body);
				return List.copyOf(parts);
			}
			int cut = safeCut(remaining, limit - prefix.length() - REOPEN_BUDGET);
			if (cut <= 0) {                 // nothing splittable — send it as it is
				parts.add(body);
				return List.copyOf(parts);
			}
			String head = remaining.substring(0, cut);
			remaining = remaining.substring(cut);
			List<String[]> open = openTags(prefix + head);

			StringBuilder part = new StringBuilder(prefix).append(stripTrailingNewlines(head));
			for (int i = open.size() - 1; i >= 0; i--) {
				part.append("</").append(open.get(i)[0]).append('>');
			}
			parts.add(part.toString());

			// Reopened with the original tag text: a bare <a> is not a link Telegram accepts.
			StringBuilder reopened = new StringBuilder();
			for (String[] tag : open) {
				reopened.append(tag[1]);
			}
			prefix = reopened.toString();
			remaining = stripLeadingNewlines(remaining);
			if (remaining.isEmpty()) {
				return List.copyOf(parts);
			}
		}
	}

	/** The largest offset within {@code limit} that lands between tags rather than inside one. */
	private static int safeCut(String text, int limit) {
		if (limit <= 0) {
			return 0;
		}
		String window = text.substring(0, Math.min(limit, text.length()));
		int lastOpen = window.lastIndexOf('<');
		int lastClose = window.lastIndexOf('>');
		if (lastOpen > lastClose) {
			window = window.substring(0, lastOpen);
		}
		window = TRAILING_ENTITY.matcher(window).replaceAll("");   // nor a half-written &amp;
		int newline = window.lastIndexOf('\n');
		return newline > 0 ? newline : window.length();
	}

	/**
	 * Every span still open at the end of {@code fragment}, outermost first.
	 *
	 * @return pairs of (tag name, the opening tag verbatim), so attributes survive reopening
	 */
	private static List<String[]> openTags(String fragment) {
		List<String[]> stack = new ArrayList<>();
		Matcher matcher = TAG.matcher(fragment);
		while (matcher.find()) {
			String name = matcher.group(2).toLowerCase(Locale.ROOT);
			if (matcher.group(1).isEmpty()) {
				stack.add(new String[] { name, matcher.group(0) });
			}
			else {
				for (int i = stack.size() - 1; i >= 0; i--) {   // tolerate a stray closer
					if (stack.get(i)[0].equals(name)) {
						stack.remove(i);
						break;
					}
				}
			}
		}
		return stack;
	}

	private static String stripTrailingNewlines(String text) {
		int end = text.length();
		while (end > 0 && text.charAt(end - 1) == '\n') {
			end--;
		}
		return text.substring(0, end);
	}

	private static String stripLeadingNewlines(String text) {
		int start = 0;
		while (start < text.length() && text.charAt(start) == '\n') {
			start++;
		}
		return text.substring(start);
	}

	/**
	 * @param offset the first update to receive; everything below it is acknowledged
	 */
	public List<Update> getUpdates(long offset) {
		ObjectNode request = MAPPER.createObjectNode()
				.put("offset", offset)
				.put("timeout", this.longPoll.toSeconds());
		// Only messages. Edits, joins and reactions are updates too, and each one that arrives
		// advances the offset without producing an answer — asking for them means paying poll
		// bandwidth for events the agent has nothing to say about.
		request.putArray("allowed_updates").add("message");
		JsonNode result = call("getUpdates", request.toString());

		List<Update> updates = new ArrayList<>();
		if (Objects.nonNull(result) && result.isArray()) {
			for (JsonNode node : result) {
				JsonNode message = node.get("message");
				if (Objects.isNull(message)) {
					// Nothing to answer, but its id must reach the caller or it comes back for ever.
					updates.add(new Update(node.path("update_id").asLong(), null, null));
					continue;
				}
				JsonNode chat = message.get("chat");
				updates.add(new Update(
						node.get("update_id").asLong(),
						Objects.isNull(chat) ? null : text(chat.get("id")),
						text(message.get("text"))));
			}
		}
		return List.copyOf(updates);
	}

	private JsonNode call(String method, String body) {
		if (!isConfigured()) {
			throw new TelegramException("No Telegram bot token is configured.");
		}
		this.usage.accept(method);

		HttpRequest request = HttpRequest.newBuilder(URI.create(this.base + this.token + "/" + method))
				.timeout(timeoutFor(method))
				.header("Content-Type", "application/json")
				.POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
				.build();
		return dispatch(method, request);
	}

	/** The send and the envelope, shared by every method — Telegram reports failure in the body. */
	private JsonNode dispatch(String method, HttpRequest request) {
		try {
			HttpResponse<String> response =
					this.http.send(request, HttpResponse.BodyHandlers.ofString());
			JsonNode envelope = parsed(method, response);
			// Telegram reports failure in the body; the status code alone is not the answer.
			if (envelope.path("ok").asBoolean(false)) {
				return envelope.get("result");
			}
			// The code is carried, not just the text: a 409 means another poller holds this token
			// and is the one failure that retrying cannot clear, so the loop must be able to tell
			// it apart from every transient error without matching on prose.
			throw new TelegramException(method + " failed: "
					+ envelope.path("description").asText("no description"),
					envelope.path("error_code").asInt(0));
		}
		catch (IOException ex) {
			// The method, never the URI — the token is in the path.
			throw new TelegramException(method + " could not be reached", ex);
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new TelegramException(method + " was interrupted", ex);
		}
	}

	/** A gateway in front of Telegram answers with a page, not JSON; that is a failed call like any other. */
	private static JsonNode parsed(String method, HttpResponse<String> response) {
		try {
			return MAPPER.readTree(response.body());
		}
		catch (JacksonException ex) {
			throw new TelegramException(method + " failed: HTTP " + response.statusCode() + " without a JSON body",
					response.statusCode());
		}
	}

	private static String text(JsonNode node) {
		return (Objects.isNull(node) || node.isNull()) ? null : node.asText();
	}

	/** A Telegram call that failed. Messages never carry the token. */
	public static class TelegramException extends RuntimeException {

		/** Telegram's own code, or zero when the call never reached it. */
		private final int errorCode;

		public TelegramException(String message) {
			this(message, 0);
		}

		public TelegramException(String message, int errorCode) {
			super(message);
			this.errorCode = errorCode;
		}

		public TelegramException(String message, Throwable cause) {
			super(message, cause);
			this.errorCode = 0;
		}

		TelegramException(String message, int errorCode, Throwable cause) {
			super(message, cause);
			this.errorCode = errorCode;
		}

		public int errorCode() {
			return this.errorCode;
		}

		/**
		 * Whether another poller already holds this bot token.
		 *
		 * <p>Telegram allows exactly one {@code getUpdates} caller per token. This is therefore not
		 * a transient failure: retrying cannot clear it, and treating it as one produces an
		 * identical log line every backoff until someone notices.
		 */
		public boolean isPollerConflict() {
			return this.errorCode == 409;
		}

	}

	/**
	 * A multi-part send that failed after some parts had arrived.
	 *
	 * <p>Carries both halves of what the caller needs: the ids that did arrive, which still have to
	 * be tracked for expiry, and the text that did not, so a retry resumes instead of repeating.
	 */
	public static class PartialSendException extends TelegramException {

		private final transient List<Long> sentIds;

		private final String unsent;

		PartialSendException(String message, int errorCode, List<Long> sentIds, String unsent,
				Throwable cause) {
			super(message, errorCode, cause);
			this.sentIds = List.copyOf(sentIds);
			this.unsent = unsent;
		}

		public List<Long> sentIds() {
			return this.sentIds;
		}

		public String unsent() {
			return this.unsent;
		}
	}
}
