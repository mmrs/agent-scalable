package capital.scalable.agent.platform;

import java.util.List;

/**
 * Generates the file that keeps the agent running, for any platform.
 *
 * <p>One definition, rendered per platform. The application owns all timing through
 * {@code @Scheduled}; the supervisor is asked only to start the process and restart it if it
 * dies. Nothing here schedules anything, which is what keeps the fifteen lines of platform-
 * specific material declarative rather than a second implementation of the monitor.
 *
 * <p>The PATH is always absolute and explicit. The Python system learned this the hard way —
 * "an earlier per-platform split meant launchd never saw the real login-shell PATH" — and a
 * supervisor that inherits a login shell's environment works when tested by hand and fails at
 * boot.
 */
public class SupervisorDescriptor {

	/** What the supervisor needs to know. */
	public record Definition(
			String label,
			String javaExecutable,
			String jarPath,
			String workingDirectory,
			List<String> pathEntries) {

		public Definition {
			pathEntries = List.copyOf(pathEntries);
		}

		public String path() {
			return String.join(":", this.pathEntries);
		}
	}

	public String render(Platform platform, Definition definition) {
		return switch (platform) {
			case MACOS -> launchAgent(definition);
			case LINUX -> systemdUnit(definition);
			case WINDOWS -> windowsService(definition);
			case UNKNOWN -> "# No supervisor is known for this platform.\n"
					+ "# Start it yourself: " + definition.javaExecutable()
					+ " -jar " + definition.jarPath() + "\n";
		};
	}

	/**
	 * A LaunchAgent, not a LaunchDaemon. A daemon runs outside the user session and cannot unlock
	 * the login keychain, which is where the broker credential lives — verified in task 1.1.
	 */
	private static String launchAgent(Definition definition) {
		return """
				<?xml version="1.0" encoding="UTF-8"?>
				<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" \
				"http://www.apple.com/DTDs/PropertyList-1.0.dtd">
				<plist version="1.0">
				<dict>
				  <key>Label</key><string>%s</string>
				  <key>ProgramArguments</key>
				  <array>
				    <string>%s</string><string>-jar</string><string>%s</string>
				  </array>
				  <key>WorkingDirectory</key><string>%s</string>
				  <!-- Explicit: a supervisor never sees a login shell's PATH. -->
				  <key>EnvironmentVariables</key>
				  <dict><key>PATH</key><string>%s</string></dict>
				  <key>RunAtLoad</key><true/>
				  <key>KeepAlive</key><true/>
				</dict>
				</plist>
				""".formatted(xml(definition.label()), xml(definition.javaExecutable()),
				xml(definition.jarPath()), xml(definition.workingDirectory()),
				xml(definition.path()));
	}

	/**
	 * Escapes a value being placed inside XML text.
	 *
	 * <p>Needed because these values are filesystem paths the user chose, and {@code &} and
	 * {@code <} are legal in a directory name — {@code ~/R&D/agent} is ordinary, not exotic. Left
	 * raw, the file is still written successfully and still contains every key, and only
	 * {@code launchctl load} rejects it: the supervisor is never installed, the server never
	 * starts at boot, and the discovery happens on cutover day or at the next reboot. Found by
	 * asking {@code plutil} rather than by reading the template.
	 */
	private static String xml(String value) {
		return value.replace("&", "&amp;")
				.replace("<", "&lt;")
				.replace(">", "&gt;")
				.replace("\"", "&quot;");
	}

	/**
	 * Escapes a value being placed in a systemd unit.
	 *
	 * <p>The same defect as {@link #xml} in a different notation: {@code %} introduces a specifier
	 * there, so a path containing one is silently rewritten into something else rather than
	 * rejected. Doubling it is the documented escape. Fixed here as well as in the plist because
	 * leaving a known bug in the renderer nobody is using yet is how it survives to the day
	 * somebody does.
	 */
	private static String unit(String value) {
		return value.replace("%", "%%");
	}

	private static String systemdUnit(Definition definition) {
		return """
				[Unit]
				Description=%s
				After=network-online.target

				[Service]
				Type=simple
				ExecStart=%s -jar %s
				WorkingDirectory=%s
				# Explicit: a unit does not inherit a login shell's PATH.
				Environment=PATH=%s
				Restart=always
				RestartSec=10

				[Install]
				WantedBy=default.target
				""".formatted(unit(definition.label()), unit(definition.javaExecutable()),
				unit(definition.jarPath()), unit(definition.workingDirectory()),
				unit(definition.path()));
	}

	private static String windowsService(Definition definition) {
		return """
				<service>
				  <id>%s</id>
				  <name>%s</name>
				  <description>Scalable portfolio monitor. Suggests; never acts.</description>
				  <executable>%s</executable>
				  <arguments>-jar "%s"</arguments>
				  <workingdirectory>%s</workingdirectory>
				  <env name="PATH" value="%s"/>
				  <onfailure action="restart" delay="10 sec"/>
				</service>
				""".formatted(xml(definition.label()), xml(definition.label()),
				xml(definition.javaExecutable()), xml(definition.jarPath()),
				xml(definition.workingDirectory()), xml(definition.path()));
	}
}
