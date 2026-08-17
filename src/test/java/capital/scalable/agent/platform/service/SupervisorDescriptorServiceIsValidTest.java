package capital.scalable.agent.platform.service;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import javax.xml.parsers.DocumentBuilderFactory;

import capital.scalable.agent.platform.Platform;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The supervisor definition is one the operating system will actually accept.
 *
 * <p>Its failure mode is the worst-timed one available: a malformed plist is not rejected when it
 * is written, only when {@code launchctl} is asked to load it — which happens once, on cutover
 * day, on a machine that is meant to start monitoring a real account.
 *
 * <p>Every other test here asserts the text contains the keys it should, which a file with an
 * unbalanced tag also does.
 *
 * <p>So this parses it. The XML check runs everywhere; {@code plutil} is macOS's own verdict and
 * runs only there, which is the only platform whose answer matters for this cutover.
 */
class SupervisorDescriptorServiceIsValidTest {

	private static final SupervisorDescriptorService DESCRIPTOR = new SupervisorDescriptorService();

	/**
	 * Values chosen to break a naive template.
	 *
	 * <p>An ampersand and angle brackets in a path are legal on a filesystem and fatal in XML if
	 * they are interpolated rather than escaped — and a working directory is user-supplied, so
	 * this is the realistic case rather than an exotic one.
	 */
	private static SupervisorDescriptorService.Definition awkward() {
		return new SupervisorDescriptorService.Definition(
				"capital.scalable.agent",
				"/opt/homebrew/opt/openjdk@25/bin/java",
				"/Users/someone/R&D <work>/agent-server.jar",
				"/Users/someone/R&D <work>",
				List.of("/opt/homebrew/bin", "/usr/bin", "/bin"));
	}

	private static SupervisorDescriptorService.Definition ordinary() {
		return new SupervisorDescriptorService.Definition(
				"capital.scalable.agent",
				"/opt/homebrew/opt/openjdk@25/bin/java",
				"/Users/someone/agent/server/target/agent-server.jar",
				"/Users/someone/agent",
				List.of("/opt/homebrew/bin", "/usr/bin", "/bin"));
	}

	@Test
	@DisplayName("the launch agent parses as XML")
	void launchAgentParses() throws Exception {
		String plist = DESCRIPTOR.render(Platform.MACOS, ordinary());

		// Parsing is the assertion. A missing close tag leaves every key present and the file
		// unloadable, which no contains() check can tell apart from a good one.
		DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
		factory.setValidating(false);
		factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
		var document = factory.newDocumentBuilder()
				.parse(new ByteArrayInputStream(plist.getBytes(StandardCharsets.UTF_8)));

		assertThat(document.getDocumentElement().getNodeName()).isEqualTo("plist");
	}

	@Test
	@DisplayName("it supervises rather than schedules")
	void itKeepsAliveAndDoesNotTick() {
		String plist = DESCRIPTOR.render(Platform.MACOS, ordinary());

		// The distinction the whole migration turns on. The retiring job carries StartInterval 60
		// and launchd is its clock; here the JVM keeps its own time with @Scheduled, and launchd
		// only restarts it. A StartInterval creeping in would spawn a second server every minute.
		assertThat(plist).contains("<key>KeepAlive</key>").contains("<key>RunAtLoad</key>");
		assertThat(plist).as("launchd must not be the scheduler in this design")
				.doesNotContain("StartInterval");
	}

	@Test
	@DisplayName("the systemd unit restarts the service and names the working directory")
	void systemdUnitIsUsable() {
		String unit = DESCRIPTOR.render(Platform.LINUX, ordinary());

		assertThat(unit).contains("Restart=always").contains("WorkingDirectory=");
		assertThat(unit).doesNotContain("OnCalendar");
	}

	@Test
	@DisplayName("a percent in a path is not read as a systemd specifier")
	void systemdSpecifiersAreEscaped() {
		// The same defect as the plist's, in a different notation: % introduces a specifier in a
		// unit file, so an unescaped one is silently rewritten into something else rather than
		// rejected. Doubling it is the documented escape.
		SupervisorDescriptorService.Definition percent = new SupervisorDescriptorService.Definition(
				"capital.scalable.agent", "/usr/bin/java", "/srv/100%25/agent.jar",
				"/srv/100%25", List.of("/usr/bin"));

		assertThat(DESCRIPTOR.render(Platform.LINUX, percent))
				.contains("/srv/100%%25/agent.jar")
				.doesNotContain("WorkingDirectory=/srv/100%25\n");
	}

	@Test
	@EnabledOnOs(OS.MAC)
	@DisplayName("plutil accepts it — macOS's own verdict, not mine")
	void plutilAcceptsIt(@TempDir Path directory) throws Exception {
		Path file = directory.resolve("com.scalable.agent.plist");
		Files.writeString(file, DESCRIPTOR.render(Platform.MACOS, ordinary()));

		assertThat(lint(file)).as("plutil rejected the generated launch agent").isZero();
	}

	@Test
	@EnabledOnOs(OS.MAC)
	@DisplayName("a path containing & or <> does not produce a broken plist")
	void awkwardPathsSurvive(@TempDir Path directory) throws Exception {
		// If this fails the fix is escaping, not forbidding the path: the user chose where the
		// repository lives, and a supervisor that silently will not load is worse than one that
		// refuses to be written.
		Path file = directory.resolve("awkward.plist");
		Files.writeString(file, DESCRIPTOR.render(Platform.MACOS, awkward()));

		assertThat(lint(file)).as("a legal filesystem path produced an unloadable plist").isZero();
	}

	private static int lint(Path file) throws IOException, InterruptedException {
		Process process = new ProcessBuilder("plutil", "-lint", file.toString())
				.redirectErrorStream(true).start();
		String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
		process.waitFor(20, TimeUnit.SECONDS);
		if (process.exitValue() != 0) {
			System.out.println("[plutil] " + output.strip());
		}
		return process.exitValue();
	}
}
