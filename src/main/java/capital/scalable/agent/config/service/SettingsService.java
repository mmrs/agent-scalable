package capital.scalable.agent.config.service;

import org.springframework.scheduling.config.ScheduledTaskRegistrar;
import org.springframework.scheduling.support.CronExpression;
import java.util.function.Supplier;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Updates;

import jakarta.validation.Validator;
import lombok.extern.slf4j.Slf4j;

import capital.scalable.agent.config.AgentProperties;
import capital.scalable.agent.config.AlertsProperties;
import capital.scalable.agent.config.ConfigWriteGuard;
import capital.scalable.agent.config.EarningsProperties;
import capital.scalable.agent.config.IngestCadenceFloor;
import capital.scalable.agent.config.EarningsReactionProperties;
import capital.scalable.agent.config.JobsProperties;
import capital.scalable.agent.config.LiveSettings;
import capital.scalable.agent.config.PnlNoticeProperties;
import capital.scalable.agent.config.PowerProperties;
import capital.scalable.agent.config.PriceProperties;
import capital.scalable.agent.config.ProjectionProperties;
import capital.scalable.agent.config.ReminderProperties;
import capital.scalable.agent.config.ResearchProperties;
import capital.scalable.agent.config.SessionExpiryProperties;
import capital.scalable.agent.config.SettingsCatalogue;
import capital.scalable.agent.config.SettingsStore;
import capital.scalable.agent.config.VerdictProperties;
import capital.scalable.agent.config.entity.SettingAuditEntity;
import capital.scalable.agent.config.repository.SettingAuditRepository;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.bind.PropertySourcesPlaceholdersResolver;
import org.springframework.boot.context.properties.bind.validation.BindValidationException;
import org.springframework.boot.context.properties.bind.validation.ValidationBindHandler;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.validation.beanvalidation.SpringValidatorAdapter;
import org.bson.Document;
import java.util.regex.Pattern;

/**
 * The sync engine: copies the {@code settings} collection into the running configuration.
 *
 * <p>One direction only. It reads the database every {@code agent.settings.reconcile} and on
 * {@link #syncNow()}, and is the only writer of the in-memory snapshot. {@link #save} writes the
 * database and then syncs, so a console change reaches memory the way a mongosh edit does.
 *
 * <p>A changed map is bound and validated the way startup binds, then swapped whole, so a reader
 * never sees half an update. A map that fails leaves the old one in force, reported in
 * {@code background_status}.
 *
 * <p>Live keys ({@link SettingsCatalogue#LIVE}) are read from here at the moment of use. Every other
 * key is still copied into the environment but changes nothing until the next start, and is listed
 * as pending until then.
 */
@Service
@Slf4j
public class SettingsService implements LiveSettings {

	/** The records the database feeds; protected ones are bound from yaml and not checked here. */
	private static final List<Class<?>> RECORDS = List.of(AgentProperties.class,
			AlertsProperties.class, EarningsProperties.class, EarningsReactionProperties.class,
			PnlNoticeProperties.class, PowerProperties.class, PriceProperties.class,
			ProjectionProperties.class, ReminderProperties.class, ResearchProperties.class,
			SessionExpiryProperties.class, JobsProperties.class);

	/** What the last sync attempt found wrong, with the values it kept. */
	public record Refusal(Instant at, String reason) {
	}

	/** A proposed change this service will not write; the message says why. */
	public static class RefusedChangeException extends RuntimeException {

		public RefusedChangeException(String message) {
			super(message);
		}
	}

	private static final ConfigWriteGuard GUARD = new ConfigWriteGuard();

	private final ConfigurableEnvironment environment;

	private final MongoTemplate mongo;

	private final SettingAuditRepository audit;

	private final Validator validator;

	private final Clock clock;

	private final AgentProperties startup;

	private final ZoneId localZone;

	private final Map<String, Object> started;

	private final Map<String, Object> defaults = SettingsStore.seed();

	private volatile Map<String, Object> current;

	private volatile AgentProperties agent;

	/** Every settings record as last synced, by type. */
	private volatile Map<Class<?>, Object> records;

	private volatile Refusal refusal;

	private volatile Instant lastSync;

	/**
	 * Console writes saved while the sync was held back, so the sync that later applies one still
	 * records it as the console's. In memory: a restart in between credits it to the sync.
	 */
	private final Map<String, Object> held = new ConcurrentHashMap<>();

	public SettingsService(ConfigurableEnvironment environment, MongoTemplate mongo,
			SettingAuditRepository audit, Validator validator, Clock clock,
			AgentProperties startup, ZoneId localZone) {
		this.environment = environment;
		this.mongo = mongo;
		this.audit = audit;
		this.validator = validator;
		this.clock = clock;
		this.startup = startup;
		this.localZone = localZone;
		this.agent = startup;
		this.started = loaded(environment);
		this.current = this.started;
		// The start read the database: that is the first sync, not a wait for the next one.
		this.lastSync = clock.instant();
		this.records = validate((MapPropertySource) environment.getPropertySources()
				.get(SettingsStore.PROPERTY_SOURCE));
	}

	/** The values the initializer put in the environment, in document shape. */
	private static Map<String, Object> loaded(ConfigurableEnvironment environment) {
		var source = environment.getPropertySources().get(SettingsStore.PROPERTY_SOURCE);
		if (Objects.isNull(source)) {
			throw new IllegalStateException("The settings property source is missing; "
					+ "SettingsPropertySourceInitializer did not run.");
		}
		return ((SettingsStore.SettingsPropertySource) source).values();
	}

	@Scheduled(fixedDelayString = "${agent.settings.reconcile}",
			initialDelayString = "${agent.settings.reconcile}")
	public void tick() {
		syncNow();
	}

	/** Re-reads the database now, for a writer that wants its change in force at once. */
	public synchronized void syncNow() {
		sync(null);
	}


	/**
	 * Re-reads the database and applies what changed. Called by the reconcile tick and after a
	 * console write; the key that write named is audited as {@code console}, the rest as {@code sync}.
	 *
	 * @return whether a changed set was bound and swapped in
	 */
	private boolean sync(String consoleKey) {
		Map<String, Object> read = SettingsStore.read(
				this.mongo.getCollection(SettingsStore.COLLECTION));
		this.lastSync = this.clock.instant();
		if (read.equals(this.current)) {
			this.refusal = null;
			this.held.clear();   // nothing held is pending once the set binds
			return false;
		}
		SettingsStore.SettingsPropertySource candidate = SettingsStore.propertySource(read);
		Map<Class<?>, Object> bound;
		try {
			bound = validate(candidate);
		}
		catch (RuntimeException ex) {
			String reason = rootMessage(ex);
			if (Objects.isNull(this.refusal) || !reason.equals(this.refusal.reason())) {
				log.warn("Settings change refused, previous values kept: {}", reason);
			}
			this.refusal = new Refusal(this.lastSync, reason);
			return false;
		}
		Map<String, Object> previous = this.current;
		this.environment.getPropertySources().replace(SettingsStore.PROPERTY_SOURCE, candidate);
		this.records = bound;
		this.agent = (AgentProperties) bound.get(AgentProperties.class);
		this.current = candidate.values();
		this.refusal = null;
		try {
			record(previous, read, consoleKey);
		}
		catch (RuntimeException ex) {
			// The values are in force already; a lost history row changes nothing already in force.
			log.warn("Settings history not written: {}", ex.getClass().getSimpleName());
		}
		this.held.clear();
		return true;
	}

	/** Binds every record against the candidate exactly as startup would, or throws naming the key. */
	private Map<Class<?>, Object> validate(MapPropertySource candidate) {
		MutablePropertySources sources = new MutablePropertySources(
				this.environment.getPropertySources());
		sources.replace(SettingsStore.PROPERTY_SOURCE, candidate);
		Binder binder = new Binder(ConfigurationPropertySources.from(sources),
				new PropertySourcesPlaceholdersResolver(sources),
				ApplicationConversionService.getSharedInstance());
		ValidationBindHandler handler = new ValidationBindHandler(
				new SpringValidatorAdapter(this.validator));
		IngestCadenceFloor.check(
				key -> Objects.toString(candidate.getProperty(key), null),
				key -> this.environment.getProperty(key, Duration.class));
		Map<Class<?>, Object> bound = new HashMap<>();
		for (Class<?> type : RECORDS) {
			String prefix = type.getAnnotation(ConfigurationProperties.class).prefix();
			bound.put(type, binder.bind(prefix, Bindable.of(type), handler)
					.orElseThrow(() -> new IllegalStateException(prefix + " binds to nothing")));
		}
		checkUnbound(new Binder(ConfigurationPropertySources.from(candidate)));
		return Map.copyOf(bound);
	}

	/** The values a start reads outside the records, where a mistyped one would end the launch. */
	private static void checkUnbound(Binder binder) {
		binder.bind("agent.pnl-notice.cron", String.class).ifBound(cron -> {
			if (!ScheduledTaskRegistrar.CRON_DISABLED.equals(cron)) {
				usable("agent.pnl-notice.cron", "a cron line of six fields", () -> CronExpression.parse(cron));
			}
		});
		binder.bind("agent.market-hours.zone", String.class).ifBound(zone ->
				usable("agent.market-hours.zone", "a time zone such as Europe/Berlin", () -> ZoneId.of(zone)));
		binder.bind("agent.power.poll", Duration.class).ifBound(poll -> {
			if (!poll.isPositive()) {
				throw new IllegalStateException("agent.power.poll must be longer than zero, such as 15s");
			}
		});
		binder.bind("agent.reports.upcoming-earnings-within", Duration.class).ifBound(within -> {
			if (within.toDays() < 1 || !within.equals(Duration.ofDays(within.toDays()))) {
				throw new IllegalStateException("agent.reports.upcoming-earnings-within must be whole days, "
						+ "at least one, such as 21d");
			}
		});
	}

	private static void usable(String key, String what, Supplier<?> parse) {
		try {
			parse.get();
		}
		catch (RuntimeException ex) {
			throw new IllegalStateException(key + " must be " + what + ": " + ex.getMessage());
		}
	}

	private void record(Map<String, Object> previous, Map<String, Object> next, String consoleKey) {
		Set<String> keys = new TreeSet<>(previous.keySet());
		keys.addAll(next.keySet());
		List<SettingAuditEntity> changes = new ArrayList<>();
		for (String key : keys) {
			if (!Objects.equals(previous.get(key), next.get(key))) {
				changes.add(new SettingAuditEntity(UUID.randomUUID().toString(), key,
						previous.get(key), next.get(key), this.lastSync,
							key.equals(consoleKey) || Objects.equals(this.held.remove(key), next.get(key))
									? "console" : "sync"));
				log.info("Setting {} changed: {} -> {}{}", key, previous.get(key), next.get(key),
						SettingsCatalogue.isLive(key) ? " (live)" : " (applies at next start)");
			}
		}
		this.audit.saveAll(changes);
	}

	/**
	 * A refused stored set less its refused keys: the values in force, plus each stored change that
	 * binds, one at a time and then those left out all together, so a pair edited to fit only each
	 * other still counts. Rarer combinations are judged as in force; the next sync still decides.
	 */
	private Map<String, Object> withoutRefused(Map<String, Object> storedSet, String key) {
		Map<String, Object> healthy = new TreeMap<>(this.current);
		Map<String, Object> left = new TreeMap<>();
		storedSet.forEach((other, pending) -> {
			if (!other.equals(key) && !Objects.equals(pending, healthy.get(other))) {
				Map<String, Object> trial = new TreeMap<>(healthy);
				trial.put(other, pending);
				if (binds(trial).isEmpty()) {
					healthy.put(other, pending);
				}
				else {
					left.put(other, pending);
				}
			}
		});
		Map<String, Object> together = new TreeMap<>(healthy);
		together.putAll(left);
		return binds(together).isEmpty() ? together : healthy;
	}

	/** Why a set of values would not bind as startup binds it; empty when it would. */
	private Optional<String> binds(Map<String, Object> values) {
		try {
			validate(SettingsStore.propertySource(values));
			return Optional.empty();
		}
		catch (RuntimeException ex) {
			return Optional.of(reason(ex));
		}
	}

	/** What a person needs from a failed bind: the validator's own messages, or the deepest cause. */
	private static String reason(Throwable ex) {
		Throwable cause = ex;
		while (Objects.nonNull(cause)) {
			if (cause instanceof BindValidationException invalid) {
				return String.join(" ", invalid.getValidationErrors().getAllErrors().stream()
						.map(error -> Objects.toString(error.getDefaultMessage(), "invalid value"))
						.distinct().toList());
			}
			if (Objects.isNull(cause.getCause()) || cause.getCause() == cause) {
				return String.valueOf(cause.getMessage());
			}
			cause = cause.getCause();
		}
		return String.valueOf(ex.getMessage());
	}

	private static String rootMessage(Throwable ex) {
		Throwable cause = ex;
		StringBuilder message = new StringBuilder(String.valueOf(ex.getMessage()));
		while (Objects.nonNull(cause.getCause()) && cause.getCause() != cause) {
			cause = cause.getCause();
			message.append(" — ").append(cause.getMessage());
		}
		return message.toString();
	}

	/** The configuration as last synced; read live keys from here at the moment of use. */
	public AgentProperties agent() {
		return this.agent;
	}

	@Override
	public <T> T get(Class<T> type) {
		Object record = this.records.get(type);
		if (Objects.isNull(record)) {
			throw new IllegalArgumentException(type.getSimpleName() + " is not a synced settings record");
		}
		return type.cast(record);
	}

	@Override
	public AgentProperties.WatchProperties watch() {
		return this.agent.watch();
	}

	/** The sell and buy lines and the re-alert ladders, as last synced. */
	@Override
	public VerdictProperties verdict() {
		return this.agent.verdict();
	}

	/** The value this process started with, which a key waiting for a start still runs on. */
	public Optional<Object> startedValue(String key) {
		return Optional.ofNullable(this.started.get(key));
	}

	/** Keys whose stored value differs from the one this process started with and are not live. */
	public Set<String> pendingRestart() {
		Set<String> keys = new TreeSet<>(this.started.keySet());
		keys.addAll(this.current.keySet());
		keys.removeIf(key -> SettingsCatalogue.isLive(key)
				|| Objects.equals(this.started.get(key), this.current.get(key)));
		return keys;
	}

	public Optional<Refusal> refusal() {
		return Optional.ofNullable(this.refusal);
	}

	public Optional<Instant> lastSync() {
		return Optional.ofNullable(this.lastSync);
	}

	/** Every key as last synced, in document shape. */
	public Map<String, Object> values() {
		return this.current;
	}

	/**
	 * The Java type a key binds to, read from the settings records; empty for a key no record
	 * component names directly, such as an entry inside a map.
	 */
	public Optional<Type> typeOf(String key) {
		return Optional.ofNullable(TYPES.get(key));
	}

	private static final Map<String, Type> TYPES = types();

	private static Map<String, Type> types() {
		Map<String, Type> types = new HashMap<>();
		for (Class<?> type : RECORDS) {
			walk(type.getAnnotation(ConfigurationProperties.class).prefix(), type, types);
		}
		return Map.copyOf(types);
	}

	private static void walk(String prefix, Class<?> record, Map<String, Type> types) {
		for (RecordComponent component : record.getRecordComponents()) {
			String key = prefix + "." + component.getName().replaceAll("([a-z0-9])([A-Z])", "$1-$2")
					.toLowerCase(Locale.ROOT);
			if (component.getType().isRecord()) {
				walk(key, component.getType(), types);
			}
			else {
				types.put(key, component.getGenericType());
			}
		}
	}

	/** What each stored key means, as the database holds it; read for the page, not kept. */
	public Map<String, String> descriptions() {
		Map<String, String> descriptions = new HashMap<>();
		for (var document : this.mongo.getCollection(SettingsStore.COLLECTION).find()
				.projection(new Document("description", 1))) {
			Object description = document.get("description");
			if (description instanceof String text) {
				descriptions.put(String.valueOf(document.get("_id")), text);
			}
		}
		return descriptions;
	}

	/** The seed's value for a key, in document shape; null when the seed has none. */
	public Object defaultOf(String key) {
		return this.defaults.get(key);
	}

	/**
	 * The higher-priority source that holds this key, if any: a profile file, an argument or an
	 * environment variable. The database value is then stored but not what runs.
	 */
	public Optional<String> heldAbove(String key) {
		for (var source : this.environment.getPropertySources()) {
			if (SettingsStore.PROPERTY_SOURCE.equals(source.getName())) {
				return Optional.empty();
			}
			if (ConfigurationPropertySources.isAttachedConfigurationPropertySource(source)) {
				continue;   // a view over every source, this one included
			}
			if (source.containsProperty(key) || source.containsProperty(key + "[0]")) {
				return Optional.of(readable(source.getName()));
			}
		}
		return Optional.empty();
	}

	private static final Pattern RESOURCE =
			Pattern.compile(".*\\[([^\\]]+?)]'.*");

	/** A property source's name as a person reads it: the file, an argument, the environment. */
	static String readable(String source) {
		if ("commandLineArgs".equals(source)) {
			return "a startup argument";
		}
		if ("systemEnvironment".equals(source)) {
			return "an environment variable";
		}
		if ("systemProperties".equals(source)) {
			return "a JVM system property";
		}
		var file = RESOURCE.matcher(source);
		if (file.matches()) {
			String path = file.group(1);
			return path.substring(path.lastIndexOf('/') + 1);
		}
		return source;
	}

	/** The form's text as the document stores it, typed like the value it replaces, then checked. */
	public Object prepare(String key, String text) {
		String name = Objects.toString(key, "").strip();
		Object template = this.current.get(name);
		if ("".equals(template) && defaultOf(name) instanceof List<?>) {
			template = defaultOf(name);
		}
		Object value = convert(name, template, Objects.toString(text, "").strip(), typeOf(name),
				defaultOf(name));
		check(name, value);
		return value;
	}

	/**
	 * Refuses a change this path may not make, or one the next start would not accept. Only a key
	 * already stored, not protected and not held by a higher source is writable, and the value must
	 * bind with the stored set less its refused keys.
	 */
	public void check(String key, Object value) {
		if (!this.current.containsKey(key)) {
			throw new RefusedChangeException(
					"No setting named '%s' is stored. Nothing was changed.".formatted(key));
		}
		if (SettingsStore.placeholder(value)) {
			throw new RefusedChangeException(("'%s' cannot hold a ${...} placeholder: it would be "
					+ "resolved against the environment. Nothing was changed.").formatted(key));
		}
		try {
			GUARD.check(key);
		}
		catch (ConfigWriteGuard.ProtectedSettingException ex) {
			throw new RefusedChangeException(ex.getMessage());
		}
		heldAbove(key).ifPresent(source -> {
			throw new RefusedChangeException(("'%s' is set in %s, which wins over the database. "
					+ "Nothing was changed.").formatted(key, source));
		});
		// Against the document itself, not what runs or what the read made of it: after a refused
		// edit those differ, and putting back the running value is exactly the repair.
		var collection = this.mongo.getCollection(SettingsStore.COLLECTION);
		Document stored = collection.find(Filters.eq("_id", key)).first();
		if (Objects.nonNull(stored) && Objects.equals(stored.get("value"), value)) {
			throw new RefusedChangeException(
					"'%s' is already %s. Nothing was changed.".formatted(key, display(value)));
		}
		// Judged against the stored set as it would bind without its refused keys: the values in
		// force plus each stored change that still binds. So a clash with a pending good edit is
		// caught, while a refused key elsewhere cannot block this one's repair or hide its problem.
		Map<String, Object> storedSet = SettingsStore.read(collection, false);
		Map<String, Object> healthy = binds(storedSet).isEmpty() ? new TreeMap<>(storedSet)
				: withoutRefused(storedSet, key);
		if (Objects.equals(healthy.get(key), value)) {
			return;   // the set it would join binds already, with this very value
		}
		healthy.put(key, value);
		binds(healthy).ifPresent(problem -> {
			throw new RefusedChangeException(problem + " Nothing was changed.");
		});
	}

	/** What a console save left behind, all read under the one lock the sync also takes. */
	public record Saved(Optional<String> blocked, boolean pendingRestart, Optional<String> stillRefused) {
	}

	/**
	 * Writes one checked value and syncs at once, returning what the page says beside it, read
	 * before any later sync can move it. The one public write; the console alone calls it.
	 */
	public synchronized Saved save(String key, Object value, String by) {
		Optional<String> blocked = apply(key, value, by);
		return new Saved(blocked, pendingRestart().contains(key), refusal().map(Refusal::reason));
	}

	/**
	 * Writes one checked value to the database and syncs at once, so a live key is in force before
	 * this returns. Memory is never written here; the sync loads it as it loads a mongosh edit.
	 *
	 * @return why the value is saved but not yet in force, when another stored value is refused
	 */
	synchronized Optional<String> apply(String key, Object value, String by) {
		check(key, value);
		Document before = this.mongo.getCollection(SettingsStore.COLLECTION).findOneAndUpdate(
				Filters.eq("_id", key), Updates.combine(Updates.set("value", value),
						Updates.set("changedAt", this.clock.instant()),
						Updates.set("changedBy", by)));
		if (Objects.isNull(before)) {
			throw new RefusedChangeException(
					"'%s' is no longer stored. Nothing was changed.".formatted(key));
		}
		this.held.put(key, value);
		Object running = this.current.get(key);
		sync(key);
		// A repair back to the value in force changes nothing in memory, so the sync records no row
		// for it, whether or not it swaps in other changes; the console's write still belongs there.
		if (Objects.equals(running, value) && !Objects.equals(before.get("value"), value)) {
			// Recorded now, refused set or not: a later sync sees no change to this key either.
			this.held.remove(key);
			try {
				this.audit.save(new SettingAuditEntity(UUID.randomUUID().toString(), key,
						before.get("value"), value, this.lastSync, by));
			}
			catch (RuntimeException ex) {
				log.warn("Settings history not written for {}: {}", key, ex.getClass().getSimpleName());
			}
		}
		// Back at its running value is in force, refused set or not; the page adds that the set is
		// still refused. Otherwise the reason names the value that holds it back.
		if (Objects.equals(this.current.get(key), value)) {
			return Optional.empty();
		}
		return Optional.of(refusal().map(refused -> "the settings sync is refused, so nothing new "
				+ "applies, and the next start will fail, until that is fixed: " + refused.reason())
				.orElse("the sync kept the previous values"));
	}

	/** A value as the page and the confirmation show it: a list as comma-separated items. */
	public static String display(Object value) {
		if (value instanceof List<?> list) {
			return String.join(", ", list.stream().map(String::valueOf).toList());
		}
		return Objects.toString(value, "");
	}

	/**
	 * Types the text like the value it replaces, an emptied list's entries like the default's. A
	 * field declared decimal takes a fraction even where the stored value is a whole number.
	 */
	private static Object convert(String key, Object template, String text, Optional<Type> declared,
			Object fallback) {
		if (template instanceof List<?> list) {
			if (text.isEmpty()) {
				return List.of();
			}
			Object element = !list.isEmpty() ? list.getFirst()
					: fallback instanceof List<?> seed && !seed.isEmpty() ? seed.getFirst() : "";
			boolean decimal = declared.map(SettingsService::listElement).map(SettingsService::isDecimal)
					.orElse(false);
			List<Object> items = new ArrayList<>();
			for (String item : text.split(",")) {
				items.add(scalar(key, element, item.strip(), decimal));
			}
			return items;
		}
		return scalar(key, template, text, declared.map(SettingsService::isDecimal).orElse(false));
	}

	private static Type listElement(Type type) {
		return type instanceof ParameterizedType generic && generic.getRawType() == List.class
				? generic.getActualTypeArguments()[0] : null;
	}

	private static boolean isDecimal(Type type) {
		return type == BigDecimal.class || type == Double.class || type == double.class
				|| type == Float.class || type == float.class;
	}

	private static Object scalar(String key, Object template, String text, boolean decimal) {
		try {
			if (decimal && template instanceof Number && (text.contains(".") || text.contains("e"))) {
				return Double.valueOf(text);
			}
			return switch (template) {
				case Boolean ignored when "true".equalsIgnoreCase(text) -> true;
				case Boolean ignored when "false".equalsIgnoreCase(text) -> false;
				case Boolean ignored -> throw new RefusedChangeException(
						"'%s' takes true or false. Nothing was changed.".formatted(key));
				case Integer ignored -> Integer.valueOf(text);
				case Long ignored -> Long.valueOf(text);
				case Double ignored -> Double.valueOf(text);
				case null, default -> text;
			};
		}
		catch (NumberFormatException ex) {
			throw new RefusedChangeException(
					"'%s' takes a number, not '%s'. Nothing was changed.".formatted(key, text));
		}
	}
}
