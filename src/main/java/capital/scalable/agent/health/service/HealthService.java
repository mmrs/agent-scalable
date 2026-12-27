package capital.scalable.agent.health.service;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryUsage;
import java.lang.management.OperatingSystemMXBean;
import java.io.File;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Arrays;
import java.util.Objects;
import java.util.function.Supplier;
import java.util.Optional;
import java.util.stream.Stream;

import org.bson.Document;

import org.springframework.core.env.Environment;
import org.springframework.data.mongodb.core.MongoTemplate;

import capital.scalable.agent.config.AgentProperties;
import capital.scalable.agent.config.CronCadence;
import capital.scalable.agent.config.IngestCadenceFloor;
import capital.scalable.agent.config.service.SettingsService;
import capital.scalable.agent.ingest.entity.IngestStateEntity;
import capital.scalable.agent.ingest.model.IngestDataset;
import capital.scalable.agent.ingest.repository.IngestStateRepository;
import capital.scalable.agent.jobs.service.JobMonitorService;
import capital.scalable.agent.platform.model.PowerReading;
import capital.scalable.agent.platform.model.RunningJar;
import capital.scalable.agent.platform.service.PowerSourceService;

/**
 * The agent's own health for the console: this process, its host, its database, the settings
 * sync and the scheduled jobs. Reads this process, the host and the database alone; the broker
 * and its session are not looked at here, since the console must never cause a broker call.
 */
public class HealthService {

	/** How a check came out: ok, warn, error, or info for a figure with no verdict. */
	public record Check(String label, String value, String state, Integer percent) {

		static Check info(String label, String value) {
			return new Check(label, value, "info", null);
		}
	}

	/** A group of checks under a heading, its state the worst of theirs. */
	public record Section(String icon, String title, String state, List<Check> checks) {
	}

	private final MongoTemplate mongo;

	private final IngestStateRepository ingestStates;

	private final SettingsService settings;

	private final JobMonitorService jobs;

	private final PowerSourceService power;

	/** Read at each use: the market hours are live settings. */
	private final Supplier<AgentProperties> agent;

	private final Environment environment;

	private final Clock clock;

	private final ZoneId zone;

	private static final Path MEMINFO = Path.of("/proc/meminfo");

	/** How long the database's size is trusted before it is asked again. */
	private static final Duration STATS_FRESH = Duration.ofMinutes(1);

	private static final Path BACKUPS = Path.of("output/backups");

	/** The backup runs daily, so an older one means a run was missed. */
	private static final Duration BACKUP_DUE = Duration.ofDays(2);

	private Document stats;

	private Instant statsAt;

	private volatile String serverVersion;

	private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm",
			Locale.ROOT);

	public HealthService(MongoTemplate mongo, IngestStateRepository ingestStates, SettingsService settings, JobMonitorService jobs,
			PowerSourceService power, Supplier<AgentProperties> agent, Environment environment, Clock clock, ZoneId zone) {
		this.agent = agent;
		this.zone = zone;
		this.mongo = mongo;
		this.ingestStates = ingestStates;
		this.settings = settings;
		this.jobs = jobs;
		this.power = power;
		this.environment = environment;
		this.clock = clock;
	}

	public List<Section> sections() {
		return List.of(setup(), application(), memory(), host(), database(), settingsSync(), ingest(), scheduled(), power());
	}

	/**
	 * Which optional parts are configured, for someone setting the agent up: on, or off with the
	 * secret that turns it on. Never a value; the CLIs are looked for on the PATH, never run.
	 */
	private Section setup() {
		List<Check> checks = List.of(
				feature("Telegram alerts and chat", "TELEGRAM_BOT_TOKEN and TELEGRAM_CHAT_ID",
						"agent.chat.token", "agent.chat.id"),
				feature("Market data and earnings", "FINNHUB_API_KEY", "agent.market.api-key"),
				feature("Console sign-in", "CONSOLE_EMAIL", "agent.console.login.email"),
				feature("Sign-in codes by email", "CONSOLE_MAIL_USER and CONSOLE_MAIL_PASSWORD",
						"spring.mail.username", "spring.mail.password"),
				feature("Sign-in link in the email", "CONSOLE_PUBLIC_URL", "agent.console.public-url"),
				feature("Browser notifications", "PUSH_VAPID_* (bin/vapid-keys.sh)",
						"agent.push.public-key", "agent.push.private-key"),
				feature("Chat's database reads", "MONGO_CHAT_URI", "agent.chat.database.uri"),
				onPath("Broker CLI (sc)", "sc"),
				onPath("Claude CLI (claude)", "claude"),
				onPath("Antigravity CLI (agy)", "agy"));
		return new Section("🧰", "Setup", "ok", checks);
	}

	private Check feature(String label, String secrets, String... properties) {
		boolean set = Arrays.stream(properties)
				.allMatch(name -> !Objects.toString(this.environment.getProperty(name), "").isBlank());
		return set ? new Check(label, "on", "ok", null) : Check.info(label, "off · set " + secrets);
	}

	private static Check onPath(String label, String command) {
		boolean found = Arrays.stream(Objects.toString(System.getenv("PATH"), "")
						.split(File.pathSeparator))
				.filter(dir -> !dir.isBlank())
				.map(dir -> Path.of(dir, command))
				.anyMatch(Files::isExecutable);
		return found ? new Check(label, "found", "ok", null) : Check.info(label, "not on the PATH");
	}

	private Section application() {
		long uptime = ManagementFactory.getRuntimeMXBean().getUptime();
		List<Check> checks = List.of(
				Check.info("Profile", String.join(", ", this.environment.getActiveProfiles())),
				Check.info("Up for", span(Duration.ofMillis(uptime))),
				Check.info("Started", STAMP.format(Instant.ofEpochMilli(
						ManagementFactory.getRuntimeMXBean().getStartTime()).atZone(this.zone))),
				Check.info("Running", RunningJar.name().isEmpty() ? "the build tree" : RunningJar.name()),
				Check.info("Java", Runtime.version().toString()),
				Check.info("Process id", String.valueOf(ProcessHandle.current().pid())));
		return new Section("🧩", "Application", "ok", checks);
	}

	private Section memory() {
		MemoryUsage heap = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
		long max = heap.getMax() > 0 ? heap.getMax() : heap.getCommitted();
		var threads = ManagementFactory.getThreadMXBean();
		long collections = 0;
		long collecting = 0;
		for (var collector : ManagementFactory.getGarbageCollectorMXBeans()) {
			collections += Math.max(0, collector.getCollectionCount());
			collecting += Math.max(0, collector.getCollectionTime());
		}
		List<Check> checks = List.of(
				new Check("Heap", bytes(heap.getUsed()) + " of " + bytes(max), "info", percent(heap.getUsed(), max)),
				Check.info("Non-heap", bytes(ManagementFactory.getMemoryMXBean().getNonHeapMemoryUsage().getUsed())),
				Check.info("Threads", threads.getThreadCount() + " live, " + threads.getPeakThreadCount() + " at peak"),
				Check.info("Garbage collection", collections + " runs, " + collecting + " ms in all"));
		return new Section("🧠", "Memory", "ok", checks);
	}

	private Section host() {
		List<Check> checks = new ArrayList<>();
		OperatingSystemMXBean system = ManagementFactory.getOperatingSystemMXBean();
		checks.add(Check.info("System", system.getName() + " " + system.getVersion() + " · "
				+ system.getAvailableProcessors() + " cores"));
		if (system.getSystemLoadAverage() >= 0) {
			checks.add(Check.info("Load (1 min)", String.format(Locale.ROOT, "%.2f", system.getSystemLoadAverage())));
		}
		// Written out: the JDK's extension shares its simple name with the standard interface.
		if (system instanceof com.sun.management.OperatingSystemMXBean host) {
			long total = host.getTotalMemorySize();
			long used = total - available(MEMINFO).orElse(host.getFreeMemorySize());
			checks.add(new Check("Memory", bytes(used) + " of " + bytes(total), "info", percent(used, total)));
			double cpu = host.getCpuLoad();
			if (cpu >= 0) {
				checks.add(new Check("CPU, whole machine", String.format(Locale.ROOT, "%.0f%%", cpu * 100),
						"info", (int) Math.round(cpu * 100)));
			}
			double mine = host.getProcessCpuLoad();
			if (mine >= 0) {
				checks.add(new Check("CPU, this agent", String.format(Locale.ROOT, "%.0f%%", mine * 100),
						"info", (int) Math.round(mine * 100)));
			}
		}
		try {
			FileStore store = Files.getFileStore(Path.of("").toAbsolutePath());
			long total = store.getTotalSpace();
			long used = total - store.getUsableSpace();
			checks.add(new Check("Disk", bytes(store.getUsableSpace()) + " free of " + bytes(total), "info",
					percent(used, total)));
		}
		catch (IOException ex) {
			checks.add(new Check("Disk", "could not be read", "warn", null));
		}
		checks.add(backup(BACKUPS, this.clock.instant()));
		return new Section("🖥️", "Host", worst(checks), checks);
	}

	/** The newest dump {@code bin/backup-db.sh} kept; it runs outside this process, so its file is the word of it. */
	static Check backup(Path dir, Instant now) {
		try (Stream<Path> files = Files.list(dir)) {
			return files.filter(file -> file.toString().endsWith(".archive.gz"))
					.map(file -> Instant.ofEpochMilli(file.toFile().lastModified()))
					.max(Comparator.naturalOrder())
					.map(at -> new Check("Database backup", span(Duration.between(at, now)) + " ago",
							at.isBefore(now.minus(BACKUP_DUE)) ? "warn" : "ok", null))
					.orElse(new Check("Database backup", "none stored", "warn", null));
		}
		catch (IOException ex) {
			return new Check("Database backup", "none stored", "warn", null);
		}
	}

	private Section database() {
		List<Check> checks = new ArrayList<>();
		try {
			long start = System.nanoTime();
			this.mongo.executeCommand(new Document("ping", 1));
			long took = (System.nanoTime() - start) / 1_000_000;
			checks.add(new Check("Connection", "answering · " + took + " ms", "ok", null));
			Document stats = stats();
			checks.add(Check.info("Database", this.mongo.getDb().getName()));
			checks.add(Check.info("Collections", String.valueOf(stats.get("collections"))));
			checks.add(Check.info("Documents", String.valueOf(stats.get("objects"))));
			checks.add(Check.info("Data", bytes(number(stats.get("dataSize"))) + " · on disk "
					+ bytes(number(stats.get("storageSize")))));
			if (Objects.isNull(this.serverVersion)) {
				this.serverVersion = this.mongo.executeCommand(new Document("buildInfo", 1)).getString("version");
			}
			checks.add(Check.info("Server", "MongoDB " + this.serverVersion));
		}
		catch (RuntimeException ex) {
			checks.add(new Check("Connection", "not answering: " + ex.getClass().getSimpleName(), "error", null));
		}
		return new Section("🗄️", "Database", worst(checks), checks);
	}

	/** The database's size, asked at most once a minute: the page refreshes every second. */
	private synchronized Document stats() {
		Instant now = this.clock.instant();
		if (Objects.isNull(this.stats) || now.isAfter(this.statsAt.plus(STATS_FRESH))) {
			this.stats = this.mongo.executeCommand(new Document("dbStats", 1));
			this.statsAt = now;
		}
		return this.stats;
	}

	private Section settingsSync() {
		List<Check> checks = new ArrayList<>();
		checks.add(this.settings.lastSync()
				.map(at -> new Check("Last sync", span(Duration.between(at, this.clock.instant())) + " ago", "ok", null))
				.orElse(new Check("Last sync", "not yet", "warn", null)));
		checks.add(this.settings.refusal()
				.map(refused -> new Check("Stored values", "refused: " + refused.reason(), "error", null))
				.orElse(new Check("Stored values", "all bind", "ok", null)));
		int pending = this.settings.pendingRestart().size();
		checks.add(new Check("Waiting for a restart", pending + (pending == 1 ? " setting" : " settings"),
				pending > 0 ? "warn" : "ok", null));
		return new Section("⚙️", "Settings", worst(checks), checks);
	}

	/** Reads the store, so a database that is down costs this section and not the page. */
	Section ingest() {
		try {
			return readIngest();
		}
		catch (RuntimeException ex) {
			return new Section("📥", "Data from the broker", "error",
					List.of(new Check("Last reads", "could not be read: " + ex.getClass().getSimpleName(), "error", null)));
		}
	}

	/** Cadence, how old the copy is and the last error of each ingested dataset. Reads the store only. */
	private Section readIngest() {
		Instant now = this.clock.instant();
		List<Check> checks = new ArrayList<>();
		for (IngestDataset dataset : IngestDataset.values()) {
			String cron = cadenceOf(dataset);
			IngestStateEntity state = this.ingestStates.findById(dataset)
					.orElseGet(() -> IngestStateEntity.none(dataset));
			Duration cadence = CronCadence.of(cron);
			String label = switch (dataset) {
				case SNAPSHOT -> "Portfolio snapshot";
				case SESSION -> "Session mode";
				case TRANSACTIONS -> "Transactions";
			};
			String every = "-".equals(cron) ? "off" : "every " + span(cadence) + " · " + cron;
			if (Objects.isNull(state.lastSuccess())) {
				checks.add(new Check(label, every + " · not read yet" + errorOf(state, now), state.failing()
						? "error" : "info", null));
				continue;
			}
			boolean stale = !"-".equals(cron) && !cadence.isZero() && expected(dataset, now, cadence.multipliedBy(3))
					&& Duration.between(state.lastSuccess(), now).compareTo(cadence.multipliedBy(3)) > 0;
			String value = every + " · read " + STAMP.format(state.lastSuccess().atZone(this.zone)) + " ("
					+ span(Duration.between(state.lastSuccess(), now)) + " ago)" + errorOf(state, now);
			checks.add(new Check(label, value, state.failing() ? "error" : stale ? "warn" : "ok", null));
		}
		return new Section("📥", "Data from the broker", worst(checks), checks);
	}

	/** Whether the dataset was due all through this span: the snapshot is not read while the market is closed. */
	boolean expected(IngestDataset dataset, Instant now, Duration span) {
		AgentProperties.MarketHoursProperties hours = this.agent.get().marketHours();
		return dataset != IngestDataset.SNAPSHOT || (hours.isOpen(now) && hours.isOpen(now.minus(span)));
	}

	private static String errorOf(IngestStateEntity state, Instant now) {
		return state.failing() ? " · last try failed " + span(Duration.between(state.lastErrorAt(), now))
				+ " ago: " + state.lastError() : "";
	}

	private String cadenceOf(IngestDataset dataset) {
		String key = switch (dataset) {
			case SNAPSHOT -> IngestCadenceFloor.SNAPSHOT_CRON;
			case SESSION -> IngestCadenceFloor.SESSION_CRON;
			case TRANSACTIONS -> IngestCadenceFloor.TRANSACTIONS_CRON;
		};
		Object live = this.settings.values().get(key);
		return Objects.nonNull(live) ? live.toString() : Objects.toString(this.environment.getProperty(key), "-");
	}

	private Section scheduled() {
		List<JobMonitorService.Job> all = this.jobs.jobs().stream()
				.filter(job -> !job.state().equals(JobMonitorService.OFF)).toList();
		long failing = all.stream().filter(job -> job.state().equals(JobMonitorService.Outcome.ERROR.stored())).count();
		long warning = all.stream().filter(job -> job.state().equals(JobMonitorService.Outcome.WARN.stored())).count();
		List<Check> checks = List.of(
				Check.info("Scheduled", String.valueOf(all.size())),
				new Check("Last run failed", String.valueOf(failing), failing > 0 ? "error" : "ok", null),
				new Check("Last run warned", String.valueOf(warning), warning > 0 ? "warn" : "ok", null));
		return new Section("⏱️", "Jobs", worst(checks), checks);
	}

	private Section power() {
		PowerReading reading;
		try {
			reading = this.power.read();
		}
		catch (RuntimeException ex) {
			reading = PowerReading.unknown();
		}
		String source = switch (reading.source()) {
			case MAINS -> "on main power";
			case BATTERY -> "on battery";
			default -> "unknown";
		};
		List<Check> checks = new ArrayList<>();
		checks.add(new Check("Source", source, switch (reading.source()) {
			case MAINS -> "ok";
			case BATTERY -> "warn";
			default -> "info";
		}, null));
		if (Objects.nonNull(reading.battery())) {
			checks.add(new Check("Battery", reading.battery() + "%", "info", reading.battery()));
		}
		return new Section("🔌", "Power", worst(checks), checks);
	}

	/**
	 * What Linux can hand a program now, cache included, as {@code free} prints it. The JVM's own
	 * figure is MemFree, which leaves the page cache out and makes a healthy host look full.
	 */
	static Optional<Long> available(Path meminfo) {
		try (Stream<String> lines = Files.lines(meminfo)) {
			return lines.filter(line -> line.startsWith("MemAvailable:")).findFirst()
					.map(line -> Long.parseLong(line.replaceAll("\\D+", "")) * 1024);
		}
		catch (IOException | RuntimeException ex) {
			return Optional.empty();
		}
	}

	private static String worst(List<Check> checks) {
		return checks.stream().anyMatch(check -> check.state().equals("error")) ? "error"
				: checks.stream().anyMatch(check -> check.state().equals("warn")) ? "warn" : "ok";
	}

	private static long number(Object value) {
		return value instanceof Number number ? number.longValue() : 0;
	}

	private static Integer percent(long part, long whole) {
		return whole <= 0 ? null : (int) Math.round(part * 100.0 / whole);
	}

	static String bytes(long bytes) {
		String[] units = { "B", "KB", "MB", "GB", "TB" };
		double value = bytes;
		int unit = 0;
		while (value >= 1024 && unit < units.length - 1) {
			value /= 1024;
			unit++;
		}
		return String.format(Locale.ROOT, unit == 0 ? "%.0f %s" : "%.1f %s", value, units[unit]);
	}

	static String span(Duration span) {
		long minutes = Math.max(0, span.toMinutes());
		if (minutes < 1) {
			return Math.max(0, span.toSeconds()) + " s";
		}
		if (minutes < 60) {
			return minutes + " min";
		}
		long hours = minutes / 60;
		return hours < 24 ? hours + " h " + minutes % 60 + " min" : hours / 24 + " d " + hours % 24 + " h";
	}
}
