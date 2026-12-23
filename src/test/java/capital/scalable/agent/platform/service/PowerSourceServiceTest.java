package capital.scalable.agent.platform.service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import capital.scalable.agent.platform.Platform;
import capital.scalable.agent.platform.model.PowerReading;
import capital.scalable.agent.platform.model.PowerSource;

import static org.assertj.core.api.Assertions.assertThat;

class PowerSourceServiceTest {

	private static final Duration TIMEOUT = Duration.ofSeconds(1);

	/** One sysfs supply directory, as the kernel lays it out. */
	private static void supply(Path root, String name, String... attributes) throws IOException {
		Path directory = Files.createDirectories(root.resolve(name));
		for (int i = 0; i < attributes.length; i += 2) {
			Files.writeString(directory.resolve(attributes[i]), attributes[i + 1] + "\n");
		}
	}

	private static PowerSourceService reading(Path root) {
		return new PowerSourceService(Platform.LINUX, TIMEOUT, root);
	}

	@Test
	@DisplayName("a charger that is online reads as main power, with the battery's charge")
	void onlineChargerIsMains(@TempDir Path root) throws IOException {
		supply(root, "AC", "type", "Mains", "online", "1");
		supply(root, "BAT0", "type", "Battery", "capacity", "78");

		assertThat(reading(root).read()).isEqualTo(new PowerReading(PowerSource.MAINS, 78));
	}

	@Test
	@DisplayName("a charger that is offline reads as battery")
	void offlineChargerIsBattery(@TempDir Path root) throws IOException {
		supply(root, "AC", "type", "Mains", "online", "0");
		supply(root, "BAT0", "type", "Battery", "capacity", "78");

		assertThat(reading(root).read()).isEqualTo(new PowerReading(PowerSource.BATTERY, 78));
	}

	@Test
	@DisplayName("one online supply is enough when another is not")
	void aDockedMachineIsOnMains(@TempDir Path root) throws IOException {
		// The regression this pins: iterating supplies and keeping the last answer meant a docked
		// laptop read as "on battery" whenever the offline charger sorted after the online dock.
		supply(root, "ADP1", "type", "Mains", "online", "1");
		supply(root, "AC", "type", "Mains", "online", "0");
		supply(root, "BAT0", "type", "Battery", "capacity", "91");

		assertThat(reading(root).read().source()).isEqualTo(PowerSource.MAINS);
	}

	@Test
	@DisplayName("a USB supply is not mistaken for the wall")
	void usbIsNotMains(@TempDir Path root) throws IOException {
		// This laptop publishes exactly this: a ucsi USB source alongside the real charger.
		supply(root, "ucsi-source-psy-USBC000:001", "type", "USB", "online", "1");
		supply(root, "AC", "type", "Mains", "online", "0");
		supply(root, "BAT0", "type", "Battery", "capacity", "78");

		assertThat(reading(root).read().source()).isEqualTo(PowerSource.BATTERY);
	}

	@Test
	@DisplayName("a host with no supplies at all reads unknown, not main power")
	void noSuppliesIsUnknown(@TempDir Path root) {
		assertThat(reading(root.resolve("absent")).read()).isEqualTo(PowerReading.unknown());
		assertThat(reading(root).read()).isEqualTo(PowerReading.unknown());
	}

	@Test
	@DisplayName("a wireless mouse's battery is not the machine's")
	void aMouseIsNotTheHost(@TempDir Path root) throws IOException {
		supply(root, "AC", "type", "Mains", "online", "0");
		supply(root, "BAT0", "type", "Battery", "scope", "Device", "capacity", "90");
		assertThat(reading(root).read()).isEqualTo(new PowerReading(PowerSource.BATTERY, null));

		supply(root, "BAT1", "type", "Battery", "capacity", "20");
		assertThat(reading(root).read()).isEqualTo(new PowerReading(PowerSource.BATTERY, 20));
	}

	@Test
	@DisplayName("a supply that publishes no capacity still gives a source")
	void chargeIsOptional(@TempDir Path root) throws IOException {
		supply(root, "AC", "type", "Mains", "online", "0");

		assertThat(reading(root).read()).isEqualTo(new PowerReading(PowerSource.BATTERY, null));
	}

	@Test
	@DisplayName("a platform with no power interface reads unknown")
	void unknownPlatformReadsNothing(@TempDir Path root) throws IOException {
		supply(root, "AC", "type", "Mains", "online", "0");

		assertThat(new PowerSourceService(Platform.UNKNOWN, TIMEOUT, root).read())
				.isEqualTo(PowerReading.unknown());
	}

	@Test
	@DisplayName("pmset output is read the way pmset prints it")
	void pmsetIsParsed() {
		// Verbatim from `pmset -g ps`, so the parse is pinned on the real shape rather than on
		// what it was assumed to be.
		assertThat(PowerSourceService.parsePowerSources("""
				Now drawing from 'AC Power'
				 -InternalBattery-0 (id=4653155)\t100%; charged; 0:00 remaining present: true
				"""))
				.isEqualTo(new PowerReading(PowerSource.MAINS, 100));

		assertThat(PowerSourceService.parsePowerSources("""
				Now drawing from 'Battery Power'
				 -InternalBattery-0 (id=4653155)\t78%; discharging; 4:12 remaining present: true
				"""))
				.isEqualTo(new PowerReading(PowerSource.BATTERY, 78));
	}

	@Test
	@DisplayName("an unfamiliar pmset source is not read as main power")
	void anUnknownSourceIsNotMains() {
		// Reading something unrecognised as main power loses the alert, which is the failure
		// nobody sees.
		assertThat(PowerSourceService.parsePowerSources("Now drawing from 'UPS Power'\n").source())
				.isEqualTo(PowerSource.BATTERY);
		assertThat(PowerSourceService.parsePowerSources("pmset: command not found"))
				.isEqualTo(PowerReading.unknown());
	}
}
