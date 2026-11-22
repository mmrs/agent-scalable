package capital.scalable.agent.health.service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("host memory counts the cache Linux would hand back as available")
class HealthServiceTest {

	@Test
	@DisplayName("MemAvailable is read, not MemFree, and a missing file gives nothing")
	void availableMemory(@TempDir Path dir) throws IOException {
		Path meminfo = dir.resolve("meminfo");
		Files.writeString(meminfo, """
				MemTotal:       16000000 kB
				MemFree:         1000000 kB
				MemAvailable:    9000000 kB
				""");

		assertThat(HealthService.available(meminfo)).contains(9_000_000L * 1024);
		assertThat(HealthService.available(dir.resolve("absent"))).isEmpty();
	}
}
