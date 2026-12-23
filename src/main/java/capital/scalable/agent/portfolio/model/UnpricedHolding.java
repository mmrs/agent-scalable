package capital.scalable.agent.portfolio.model;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A position the broker named without a price, as the read's issue states it.
 *
 * @param isin "?" when the broker gave none
 */
public record UnpricedHolding(String name, String isin, String issue) {

	/** How {@code NormaliserService} opens such an issue; the name may hold brackets of its own. */
	private static final Pattern ISSUE = Pattern.compile("^(.*) \\(([^()]*)\\): .*", Pattern.DOTALL);

	/** Each position once: the unpriced ISINs of a read hold watched names too. */
	public static List<UnpricedHolding> in(List<String> issues) {
		return issues.stream().map(ISSUE::matcher).filter(Matcher::matches)
				.map(issue -> new UnpricedHolding(issue.group(1), issue.group(2), issue.group())).toList();
	}
}
