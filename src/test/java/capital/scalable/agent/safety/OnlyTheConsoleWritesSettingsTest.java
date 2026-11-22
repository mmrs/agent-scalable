package capital.scalable.agent.safety;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.config.SettingsStore;
import capital.scalable.agent.config.repository.SettingAuditRepository;
import capital.scalable.agent.config.service.SettingsService;
import capital.scalable.agent.console.service.SettingChangeService;
import capital.scalable.agent.platform.service.ServiceRestartService;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

/**
 * Settings change from the console behind a Telegram code, or by hand in mongosh. No MCP tool and
 * no chat path may write them: a chat that could tune its own monitor would not be one.
 */
class OnlyTheConsoleWritesSettingsTest {

	private static final JavaClasses PRODUCTION = new ClassFileImporter()
			.withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
			.importPackages("capital.scalable.agent");

	@Test
	@DisplayName("no MCP tool and no chat class reaches the settings store or its write path")
	void mcpAndChatCannotWrite() {
		noClasses().that().resideInAnyPackage("..agent.mcp..", "..agent.chat..")
				.should().dependOnClassesThat().belongToAnyOf(SettingsService.class, SettingsStore.class,
						SettingAuditRepository.class, SettingChangeService.class)
				.because("only the console writes settings; MCP and chat read them through LiveSettings")
				.check(PRODUCTION);
	}

	@Test
	@DisplayName("only the console calls the database write")
	void onlyTheConsoleApplies() {
		noClasses().that().resideOutsideOfPackage("..agent.console..")
				.and().doNotBelongToAnyOf(SettingsService.class)
				.should().callMethod(SettingsService.class, "apply", String.class, Object.class, String.class)
				.orShould().callMethod(SettingsService.class, "save", String.class, Object.class, String.class)
				.because("a confirmed console change is the one path that writes settings")
				.check(PRODUCTION);
	}

	@Test
	@DisplayName("only the console reaches the restart, behind its Telegram code")
	void onlyTheConsoleRestarts() {
		noClasses().that().resideOutsideOfPackage("..agent.console..")
				.and().doNotBelongToAnyOf(ServiceRestartService.class)
				.should().dependOnClassesThat().belongToAnyOf(ServiceRestartService.class)
				.because("a restart applies the settings waiting for a start, so it is the console's "
						+ "alone, as writing them is; no tool and no chat path may stop the agent")
				.check(PRODUCTION);
	}
}
