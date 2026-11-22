package capital.scalable.agent.platform.model;

import java.io.IOException;

import org.springframework.boot.system.ApplicationHome;

/** The jar this process runs, named through the deploy pointer to its timestamped file. */
public final class RunningJar {

	private RunningJar() {
	}

	/** Its file name, or empty when running from the build tree or unreadable. */
	public static String name() {
		try {
			String name = new ApplicationHome(RunningJar.class).getSource().toPath().toRealPath()
					.getFileName().toString();
			return name.endsWith(".jar") ? name : "";
		}
		catch (IOException | RuntimeException ex) {
			return "";
		}
	}
}
