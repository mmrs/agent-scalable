package capital.scalable.agent.reports.model;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

/** The colour beside a researched move, read off the words the research used. */
class LevelToneTest {

	@ParameterizedTest
	@CsvSource(nullValues = "none", value = {"-1.2%,down", "~-0.1%,down", "▼ 1.2%,down", "Down 1.2%,down",
			"+0.4%,up", "0.4%,up", "▲ 0.4%,up", "near flat,none",
			"0.4% lower,down", "1.2% down,down", "0.4% higher,up", "0.0%,none", "0.05%,up", "0.5% higher off its lows,up", "45 points lower,down",
			"1.5% off its lows,up", "2% off the day's low,up", "0.4% off,down", "1.5% off at session lows,down",
			"5 bps lower,down", "1.2 percent down,down", "3 basis points lower,down", "0 bps,none",
			"'5,123 (-1.2%)',down", "'5,123 (+1.2%)',up", "5-7% higher,up",
			"1.5% off its 52-week low,up", "1.5% off 52-week lows,up", "'5,123 points (-1.2%)',down",
			"'41,230 pts, -0.6%',down", "1.2% decline,down", "'5,123 ▼ 1.2%',down", "0.5% (-0.2% yesterday),up"})
	@DisplayName("a fall is never coloured as a rise, and unclear words get no colour")
	void toneOfTheWords(String change, String tone) {
		assertThat(ReportDocuments.toneOf(change)).isEqualTo(tone);
	}
}
