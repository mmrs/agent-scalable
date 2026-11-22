package capital.scalable.agent.config;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.mongodb.MongoBulkWriteException;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.model.InsertManyOptions;
import lombok.extern.slf4j.Slf4j;
import org.bson.Document;

import org.springframework.boot.env.OriginTrackedMapPropertySource;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.origin.OriginTrackedValue;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;
import java.util.concurrent.ConcurrentHashMap;
import java.util.Deque;
import java.util.ArrayDeque;
import java.nio.charset.StandardCharsets;
import com.mongodb.client.model.WriteModel;
import com.mongodb.client.model.UpdateOneModel;

/**
 * The {@code settings} collection as plain driver documents: the seed, the read, and the flat
 * property map Spring binds from.
 *
 * <p>Plain driver rather than Spring Data because the first read happens before any bean exists; the
 * sync service uses the same helpers so both reads mean the same thing.
 */
@Slf4j
public final class SettingsStore {

	public static final String COLLECTION = "settings";

	public static final String PROPERTY_SOURCE = "settings-database";

	public static final String SEED = "settings-seed.yaml";

	/** Plain-language descriptions for the console, ahead of the seed's comments where both exist. */
	public static final String DESCRIPTIONS = "settings-descriptions.yaml";

	private static final Pattern INDEXED = Pattern.compile("^(.+)\\[(\\d+)]$");

	private SettingsStore() {
	}

	private static volatile Map<String, Object> seed;

	/** One entry per key, a list collapsed into one value, in the shape a document stores it. */
	public static Map<String, Object> seed() {
		if (Objects.isNull(seed)) {
			seed = Collections.unmodifiableMap(parseSeed());
		}
		return seed;
	}

	private static Map<String, Object> parseSeed() {
		try {
			List<PropertySource<?>> loaded = new YamlPropertySourceLoader()
					.load(SEED, new ClassPathResource(SEED));
			Map<String, Object> flat = new LinkedHashMap<>();
			for (PropertySource<?> source : loaded) {
				((OriginTrackedMapPropertySource) source).getSource().forEach((key, value) ->
						flat.put(key, value instanceof OriginTrackedValue tracked
								? tracked.getValue() : value));
			}
			return collapse(flat);
		}
		catch (IOException ex) {
			throw new UncheckedIOException("cannot read " + SEED, ex);
		}
	}

	/** {@code a[0]}, {@code a[1]} become one list under {@code a}; an empty yaml list stays empty. */
	static Map<String, Object> collapse(Map<String, Object> flat) {
		Map<String, Object> collapsed = new LinkedHashMap<>();
		Map<String, TreeMap<Integer, Object>> lists = new LinkedHashMap<>();
		flat.forEach((key, value) -> {
			Matcher matcher = INDEXED.matcher(key);
			if (matcher.matches()) {
				lists.computeIfAbsent(matcher.group(1), k -> {
					collapsed.put(k, null);   // keeps the key's place in file order
					return new TreeMap<>();
				}).put(Integer.parseInt(matcher.group(2)), value);
			}
			else {
				// YAML's [] arrives as an empty string and stays one: it binds back to an empty list
				collapsed.put(key, value);
			}
		});
		lists.forEach((key, items) -> collapsed.put(key, new ArrayList<>(items.values())));
		return collapsed;
	}

	private static final Pattern KEY_LINE = Pattern.compile("^( *)([A-Za-z0-9_-]+):.*$");

	/**
	 * What each key means, as the console shows it: the text in {@link #DESCRIPTIONS} where the key
	 * is named there, else the comment block above it in the seed.
	 */
	public static Map<String, String> descriptions() {
		Map<String, String> descriptions = new LinkedHashMap<>(seedComments());
		try {
			for (PropertySource<?> source : new YamlPropertySourceLoader()
					.load(DESCRIPTIONS, new ClassPathResource(DESCRIPTIONS))) {
				((OriginTrackedMapPropertySource) source).getSource().forEach((key, value) ->
						descriptions.put(key, String.valueOf(value instanceof OriginTrackedValue tracked
								? tracked.getValue() : value)));
			}
		}
		catch (IOException ex) {
			throw new UncheckedIOException("cannot read " + DESCRIPTIONS, ex);
		}
		return descriptions;
	}

	/**
	 * The comment block directly above each key in the seed, a blank line ending a block. Section
	 * headers get theirs too, so the console can introduce a group.
	 */
	static Map<String, String> seedComments() {
		String text;
		try (var in = new ClassPathResource(SEED).getInputStream()) {
			text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
		}
		catch (IOException ex) {
			throw new UncheckedIOException("cannot read " + SEED, ex);
		}
		Map<String, String> descriptions = new LinkedHashMap<>();
		Deque<Map.Entry<Integer, String>> path = new ArrayDeque<>();
		List<String> block = new ArrayList<>();
		for (String line : text.split("\n")) {
			String stripped = line.strip();
			if (stripped.isEmpty()) {
				block.clear();
				continue;
			}
			if (stripped.startsWith("#")) {
				String comment = stripped.substring(1).strip();
				if (!comment.startsWith("──")) {
					block.add(comment);
				}
				continue;
			}
			Matcher key = KEY_LINE.matcher(line);
			if (!key.matches()) {
				block.clear();   // a list item, or a value continued on the next line
				continue;
			}
			int indent = key.group(1).length();
			while (!path.isEmpty() && path.peekLast().getKey() >= indent) {
				path.removeLast();
			}
			path.addLast(Map.entry(indent, key.group(2)));
			if (!block.isEmpty()) {
				descriptions.put(String.join(".", path.stream().map(Map.Entry::getValue).toList()),
						paragraphs(block));
				block.clear();
			}
		}
		return descriptions;
	}

	/** Comment lines joined back into prose; an empty comment line separates paragraphs. */
	private static String paragraphs(List<String> lines) {
		StringBuilder text = new StringBuilder();
		for (String line : lines) {
			if (line.isEmpty()) {
				text.append("\n\n");
			}
			else {
				if (!text.isEmpty() && text.charAt(text.length() - 1) != '\n') {
					text.append(' ');
				}
				text.append(line);
			}
		}
		return text.toString().strip();
	}

	/**
	 * Writes each stored key's description where it differs from the seed's. Documentation, not a
	 * setting: it ships with the code, so it is kept current while values are never touched.
	 */
	public static int describe(MongoCollection<Document> settings, Map<String, String> descriptions) {
		List<WriteModel<Document>> updates = new ArrayList<>();
		for (Document document : settings.find().projection(new Document("description", 1))) {
			String key = String.valueOf(document.get("_id"));
			String description = descriptions.get(key);
			if (Objects.nonNull(description) && !description.equals(document.getString("description"))) {
				updates.add(new UpdateOneModel<>(new Document("_id", key),
						new Document("$set", new Document("description", description))));
			}
		}
		if (!updates.isEmpty()) {
			settings.bulkWrite(updates);
		}
		return updates.size();
	}

	/** Inserts the seed's keys the collection lacks; never touches one that exists. */
	public static List<String> seedMissing(MongoCollection<Document> settings,
			Map<String, Object> seed, Instant now) {
		Map<String, Object> present = read(settings, false);
		List<Document> missing = new ArrayList<>();
		seed.forEach((key, value) -> {
			if (!present.containsKey(key) && !SettingsCatalogue.isProtected(key)) {
				missing.add(new Document("_id", key).append("value", value)
						.append("changedAt", now).append("changedBy", "seed"));
			}
		});
		if (missing.isEmpty()) {
			return List.of();
		}
		try {
			settings.insertMany(missing, new InsertManyOptions().ordered(false));
		}
		catch (MongoBulkWriteException ex) {
			// A second instance seeding at the same moment; its copy is the same seed.
			if (ex.getWriteErrors().stream().anyMatch(error -> error.getCode() != 11000)) {
				throw ex;
			}
		}
		return missing.stream().map(document -> document.getString("_id")).toList();
	}

	/** Every stored key and its value; protected keys skipped and named in the log. */
	public static Map<String, Object> read(MongoCollection<Document> settings) {
		return read(settings, true);
	}

	/** As {@link #read(MongoCollection)}; {@code report} false for a check that should not log. */
	public static Map<String, Object> read(MongoCollection<Document> settings, boolean report) {
		Set<String> known = seedKeys();
		Map<String, Object> values = new TreeMap<>();
		for (Document document : settings.find()) {
			String key = String.valueOf(document.get("_id"));
			Object value = document.get("value");
			String refused = SettingsCatalogue.isProtected(key)
					? "it is protected and read from application.yaml only"
					: !known.contains(key) ? "the seed names no such key" : null;
			if (Objects.nonNull(refused)) {
				warnOnce(report, key, refused);
				continue;
			}
			if (placeholder(value)) {
				// The seed's value stands in, so a bad edit is refused without leaving the key
				// unset, which would stop the next start.
				warnOnce(report, key, "its value holds a ${...} placeholder, so the seed's default is used");
				value = seed().get(key);
			}
			values.put(key, value);
		}
		return values;
	}

	private static final Set<String> WARNED = ConcurrentHashMap.newKeySet();

	/** Each ignored document is named once per process, not at every minute's sync. */
	private static void warnOnce(boolean report, String key, String reason) {
		if (report && WARNED.add(key + "|" + reason)) {
			log.warn("Ignored settings document {}: {}.", key, reason);
		}
	}

	private static volatile Set<String> seedKeys;

	/** The keys the seed ships, read once: only these are ever taken from the database. */
	private static Set<String> seedKeys() {
		if (Objects.isNull(seedKeys)) {
			seedKeys = Set.copyOf(seed().keySet());
		}
		return seedKeys;
	}

	/**
	 * A value written as {@code ${...}} would be resolved against the whole environment, secrets
	 * included, and could print one into a report. No setting needs one.
	 */
	public static boolean placeholder(Object value) {
		if (value instanceof List<?> list) {
			return list.stream().anyMatch(SettingsStore::placeholder);
		}
		return value instanceof String text && text.contains("${");
	}

	/** The settings as Spring resolves them, keeping the document-shaped values they came from. */
	public static final class SettingsPropertySource extends MapPropertySource {

		private final Map<String, Object> values;

		SettingsPropertySource(Map<String, Object> flat, Map<String, Object> values) {
			super(PROPERTY_SOURCE, flat);
			this.values = Collections.unmodifiableMap(new TreeMap<>(values));
		}

		public Map<String, Object> values() {
			return this.values;
		}
	}

	/** The map Spring resolves {@code ${agent.…}} from: a list goes back to indexed keys. */
	public static SettingsPropertySource propertySource(Map<String, Object> values) {
		Map<String, Object> flat = new LinkedHashMap<>();
		values.forEach((key, value) -> {
			if (value instanceof List<?> list) {
				if (list.isEmpty()) {
					flat.put(key, "");
				}
				for (int i = 0; i < list.size(); i++) {
					flat.put(key + "[" + i + "]", list.get(i));
				}
			}
			else {
				flat.put(key, value);
			}
		});
		return new SettingsPropertySource(flat, values);
	}
}
