package capital.scalable.agent.portfolio.service;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Objects;
import java.util.function.Supplier;

import capital.scalable.agent.config.AccountValueProperties;
import capital.scalable.agent.config.LiveSettings;
import capital.scalable.agent.portfolio.entity.AccountValueEntity;
import capital.scalable.agent.portfolio.entity.AccountValueEntity.Source;
import capital.scalable.agent.portfolio.repository.AccountValueRepository;

import org.bson.types.Decimal128;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Keeps the day's account total from the snapshot a monitor cycle already read: no broker call.
 *
 * <p>Every cycle overwrites the day's row, so the day ends on the last total the broker gave. No
 * session gate: an after-hours move is the account's real value, and a closed market's cycle reads
 * no snapshot to begin with.
 */
@Service
public class AccountValueCaptureService {

	private final AccountValueRepository repository;

	private final ZoneId localZone;

	/** Read at each capture, so switching it off applies to the next cycle. */
	private final Supplier<AccountValueProperties> properties;

	@Autowired
	public AccountValueCaptureService(AccountValueRepository repository, ZoneId localZone,
			LiveSettings settings) {
		this(repository, localZone, () -> settings.get(AccountValueProperties.class));
	}

	/** Fixed values, for a test. */
	public AccountValueCaptureService(AccountValueRepository repository, ZoneId localZone,
			Supplier<AccountValueProperties> properties) {
		this.repository = repository;
		this.localZone = localZone;
		this.properties = properties;
	}

	/**
	 * Writes the cycle's total over the day's row.
	 *
	 * @param at the instant the cycle observed, whose civil date in the market's zone is the day
	 * @return whether a row was written; not when switched off or the broker gave no total
	 */
	public boolean capture(String currency, BigDecimal total, BigDecimal cash, Instant at) {
		if (!Boolean.TRUE.equals(this.properties.get().enabled()) || Objects.isNull(total)) {
			return false;
		}
		String date = LocalDate.ofInstant(at, this.localZone).toString();
		this.repository.save(new AccountValueEntity(AccountValueEntity.idOf(date, Source.OBSERVED),
				date, Source.OBSERVED, currency, new Decimal128(total),
				Objects.isNull(cash) ? null : new Decimal128(cash), at, null));
		return true;
	}
}
