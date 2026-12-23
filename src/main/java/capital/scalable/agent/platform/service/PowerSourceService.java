package capital.scalable.agent.platform.service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import capital.scalable.agent.config.PowerProperties;
import capital.scalable.agent.platform.Platform;
import capital.scalable.agent.platform.model.PowerReading;
import capital.scalable.agent.platform.model.PowerSource;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Reads whether the host is on main power or on battery.
 *
 * <p>The third thing this application cannot do portably, collected behind the same seam as the
 * supervisor descriptor and the desktop banner rather than as an inline OS check.
 *
 * <p>Nothing here throws. A host with no power interface, an unreadable file and a refused
 * subprocess all read {@link PowerSource#UNKNOWN}, because a monitor that cannot see the wall
 * socket must still monitor the portfolio.
 */
@Service
public class PowerSourceService {

	private static final Path SUPPLY_ROOT = Path.of("/sys/class/power_supply");

	/** The kernel's own value in {@code <supply>/type}, not our wording — do not reword it. */
	private static final String MAINS = "Mains";

	private static final String BATTERY = "Battery";

	private static final Pattern DRAWING = Pattern.compile("Now drawing from '([^']+)'");

	private static final Pattern PERCENT = Pattern.compile("(\\d{1,3})%");

	private final Platform platform;

	private final Duration timeout;

	private final Path supplies;

	/** Annotated because the test constructor below makes two, and the container must not guess. */
	@Autowired
	public PowerSourceService(Platform platform, PowerProperties properties) {
		this(platform, properties.readTimeout(), SUPPLY_ROOT);
	}

	/** @param supplies overridable so a test can lay out a sysfs tree instead of unplugging one */
	PowerSourceService(Platform platform, Duration timeout, Path supplies) {
		this.platform = platform;
		this.timeout = timeout;
		this.supplies = supplies;
	}

	public PowerReading read() {
		return switch (this.platform) {
			case LINUX -> fromSysfs();
			case MACOS -> fromPmset();
			case UNKNOWN -> PowerReading.unknown();
		};
	}

	/**
	 * Every supply is examined rather than the one named {@code AC}: the directory is called
	 * {@code AC} here, {@code ACAD} and {@code ADP1} elsewhere, and a docked machine has two.
	 */
	private PowerReading fromSysfs() {
		List<Path> entries;
		try (Stream<Path> listing = Files.list(this.supplies)) {
			entries = listing.toList();
		}
		catch (IOException ex) {
			return PowerReading.unknown();   // no sysfs, or no supplies — not a failure
		}

		PowerSource source = PowerSource.UNKNOWN;
		Integer battery = null;
		for (Path supply : entries) {
			String type = valueIn(supply, "type");
			if (MAINS.equals(type)) {
				// Any one online is enough, and a later offline charger must not undo it.
				if ("1".equals(valueIn(supply, "online"))) {
					source = PowerSource.MAINS;
				}
				else if (source != PowerSource.MAINS) {
					source = PowerSource.BATTERY;
				}
			}
			// A wireless mouse's battery is listed here too, scoped to the device rather than the host.
			else if (BATTERY.equals(type) && Objects.isNull(battery)
					&& !"Device".equals(valueIn(supply, "scope"))) {
				battery = number(valueIn(supply, "capacity"));
			}
		}
		return new PowerReading(source, battery);
	}

	private PowerReading fromPmset() {
		try {
			Process process = new ProcessBuilder("pmset", "-g", "ps")
					.redirectErrorStream(true).start();
			// Waited for before it is read: a hung one never closes its output, and a few lines fit the pipe.
			if (!process.waitFor(this.timeout.toMillis(), TimeUnit.MILLISECONDS)) {
				process.destroyForcibly();
				return PowerReading.unknown();
			}
			String output = new String(process.getInputStream().readAllBytes(),
					StandardCharsets.UTF_8);
			return process.exitValue() == 0 ? parsePowerSources(output) : PowerReading.unknown();
		}
		catch (IOException ex) {
			return PowerReading.unknown();
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			return PowerReading.unknown();
		}
	}

	/** Package-private so the parse is pinned on a real {@code pmset -g ps} transcript. */
	static PowerReading parsePowerSources(String output) {
		Matcher drawing = DRAWING.matcher(Objects.isNull(output) ? "" : output);
		if (!drawing.find()) {
			return PowerReading.unknown();
		}
		// "AC Power" against anything else, rather than matching "Battery Power": reading an
		// unfamiliar source as main power is the direction that loses the alert.
		PowerSource source = drawing.group(1).startsWith("AC") ? PowerSource.MAINS
				: PowerSource.BATTERY;
		Matcher percent = PERCENT.matcher(output);
		return new PowerReading(source, percent.find() ? Integer.valueOf(percent.group(1)) : null);
	}

	private static String valueIn(Path supply, String file) {
		try {
			return Files.readString(supply.resolve(file), StandardCharsets.UTF_8).strip();
		}
		catch (IOException ex) {
			return "";   // a supply that does not publish this attribute
		}
	}

	private static Integer number(String value) {
		try {
			return value.isEmpty() ? null : Integer.valueOf(value);
		}
		catch (NumberFormatException ex) {
			return null;
		}
	}
}
