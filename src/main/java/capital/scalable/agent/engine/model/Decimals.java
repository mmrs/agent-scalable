package capital.scalable.agent.engine.model;

import java.math.MathContext;

/**
 * How this system does decimal arithmetic.
 *
 * <p>Division needs an explicit context: a ratio such as one third has no exact decimal form, and
 * {@code BigDecimal} throws rather than rounding when it is not told what to do. Thirty-four
 * significant digits is IEEE 754-2008 decimal128 — far beyond any figure the broker quotes, so
 * rounding here cannot reach a number anyone sees.
 *
 * <p>It does not make the arithmetic exact. Non-terminating division still rounds, which is why
 * derived money is compared within a tolerance rather than bit-for-bit (design D8).
 */
public final class Decimals {

	public static final MathContext MATH = MathContext.DECIMAL128;

	private Decimals() {
	}
}
