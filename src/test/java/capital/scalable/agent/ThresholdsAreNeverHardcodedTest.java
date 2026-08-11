package capital.scalable.agent;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.Set;
import java.util.regex.Pattern;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noFields;

/**
 * The counterpart to {@code AgentPropertiesTest}.
 *
 * <p>Validation guarantees a configured threshold is present. It cannot see a number written
 * inline in a service, which is how the rule actually gets broken — someone needs a percentage,
 * types {@code 7.0}, and the config file quietly stops being the source of truth. This is the
 * Java counterpart of the Python suite's {@code test_config.py}, which exists for the same
 * reason.
 */
class ThresholdsAreNeverHardcodedTest {

	private static final JavaClasses PRODUCTION_CLASSES = new ClassFileImporter()
			.withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
			.importPackages("capital.scalable.agent");

	/**
	 * Names that denote a tunable. Matches the Python suite's approach in
	 * {@code test_config.py}, which scans for identifiers like {@code threshold} or
	 * {@code sell_profit} assigned a number rather than banning every constant — that suite's own
	 * {@code _EPSILON} would otherwise be an offender, and a rule that flags arithmetic constants
	 * gets suppressed rather than obeyed.
	 */
	/**
	 * A tunable is a number. An enum case such as {@code Toward.GAIN_FROM_SELL} is a name, not a
	 * value, and flagging it would push the rule towards being suppressed rather than obeyed.
	 */
	private static final Set<String> NUMERIC_TYPES = Set.of(
			BigDecimal.class.getName(), BigInteger.class.getName(),
			Integer.class.getName(), Long.class.getName(), Double.class.getName(),
			Float.class.getName(), "int", "long", "double", "float", "short");

	private static final Pattern TUNABLE_NAME = Pattern.compile(
			"(?i).*(threshold|cooldown|interval|retention|percent|pct|min_?abs|sell_?profit"
					+ "|buy_?dip|realert|refire|escalate|max_?age|limit|gain|dip).*");

	@Test
	@DisplayName("no constant stands in for a configurable threshold")
	void noThresholdConstants() {
		ArchRule rule = noFields()
				.that().areStatic()
				.and(com.tngtech.archunit.base.DescribedPredicate.describe(
						"hold a number",
						field -> NUMERIC_TYPES.contains(field.getRawType().getName())))
				.and(com.tngtech.archunit.base.DescribedPredicate.describe(
						"are named like a tunable",
						field -> TUNABLE_NAME.matcher(field.getName()).matches()))
				.should().beDeclaredInClassesThat()
				.resideOutsideOfPackage("capital.scalable.agent.config..")
				.because("a constant named like a tunable has escaped agent.toml; bind it through "
						+ "AgentProperties instead");
		rule.allowEmptyShould(true).check(PRODUCTION_CLASSES);
	}

	@Test
	@DisplayName("the scan actually covers the application")
	void scanIsNotVacuous() {
		// Every rule here permits an empty result, so a scan that quietly matched nothing would
		// retire all of them at once. The Python suite guards its equivalent the same way.
		org.assertj.core.api.Assertions.assertThat(PRODUCTION_CLASSES)
				.as("no production classes imported — did the package move?")
				.hasSizeGreaterThan(5);
	}

	@Test
	@DisplayName("only the config package reads configuration properties directly")
	void onlyConfigPackageBindsProperties() {
		ArchRule rule = noClasses()
				.that().resideOutsideOfPackage("capital.scalable.agent.config..")
				.should().beAnnotatedWith(
						org.springframework.boot.context.properties.ConfigurationProperties.class)
				.because("tunables are declared in one place so the full set stays reviewable");
		rule.allowEmptyShould(true).check(PRODUCTION_CLASSES);
	}

	@Test
	@DisplayName("nothing in the engine reaches for the environment behind config's back")
	void engineDoesNotReadTheEnvironment() {
		ArchRule rule = noClasses()
				.that().resideInAPackage("capital.scalable.agent.engine..")
				.should().callMethod(System.class, "getenv", String.class)
				.orShould().callMethod(System.class, "getProperty", String.class)
				.because("the engine must be a pure function of its inputs, so the same fixtures "
						+ "always produce the same verdicts");
		rule.allowEmptyShould(true).check(PRODUCTION_CLASSES);
	}
}
