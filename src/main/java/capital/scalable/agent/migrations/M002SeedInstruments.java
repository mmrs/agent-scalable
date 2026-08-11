package capital.scalable.agent.migrations;

import java.util.List;

import io.mongock.api.annotations.ChangeUnit;
import io.mongock.api.annotations.Execution;
import io.mongock.api.annotations.RollbackExecution;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import capital.scalable.agent.config.entity.InstrumentEntity;
import capital.scalable.agent.config.repository.InstrumentDocumentRepository;
import capital.scalable.agent.config.repository.InstrumentRepository;
import capital.scalable.agent.config.repository.MongoInstrumentRepository;

/**
 * Puts the shipped instrument table into the database.
 *
 * <p>The rows are here rather than in a resource file, because a migration's data is frozen: this runs
 * once and is recorded in the changelog, so a file that looked editable would invite a change that
 * silently never applied. Correcting a symbol after this has run is a new {@code M00N}, or one call to
 * {@code set_instrument_override}.
 *
 * <p>Insert, never upsert, so a row already changed from chat wins over the shipped one — the table
 * below is the older answer. That also makes it safe to re-run, which matters because
 * {@link #rollback()} deliberately does nothing: deleting these rows would un-mute every muted name.
 */
@Slf4j
@RequiredArgsConstructor
@ChangeUnit(id = "seedInstruments-002", order = "002", author = "system")
public class M002SeedInstruments {

	private final InstrumentDocumentRepository documents;

	@Execution
	public void changeSet() {
		seedInto(new MongoInstrumentRepository(this.documents));
	}

	@RollbackExecution
	public void rollback() {
		// Nothing. Removing the rows is the un-mute this migration exists to prevent.
	}

	/**
	 * Insert whatever is missing.
	 *
	 * <p>Public and static because a run with no database has no migrator to apply this, and must still
	 * serve the same table — without it there are no market-data symbols at all, so earnings and news
	 * report nothing while everything appears to work.
	 *
	 * @return how many rows were new
	 */
	public static int seedInto(InstrumentRepository instruments) {
		int written = 0;
		for (InstrumentEntity row : SHIPPED) {
			// seed, not insertIfAbsent: a cycle can discover a held instrument before this runs, and a
			// refused insert would leave that row blank forever — nothing retries a recorded migration.
			if (instruments.seed(row)) {
				written++;
			}
		}
		log.info("Instrument table: {} of {} shipped rows written, the rest already complete.",
				written, SHIPPED.size());
		return written;
	}

	public static List<InstrumentEntity> shipped() {
		return SHIPPED;
	}

	private static InstrumentEntity row(String isin, String name, String financeSymbol) {
		return new InstrumentEntity(isin, name, financeSymbol, null, null, null, null, null, "seed",
				"shipped instrument table", null, "seed", null, null, List.of());
	}

	private static InstrumentEntity muted(String isin, String name, String financeSymbol,
			String note) {
		return new InstrumentEntity(isin, name, financeSymbol, true, note, null, null, null, "seed",
				note, null, "seed", null, null, List.of());
	}

	/**
	 * The 78 mappings the broker does not supply. Most holdings come back with no ticker at all, so
	 * without these the earnings calendar and the news lookups have nothing to search on.
	 */
	private static final List<InstrumentEntity> SHIPPED = List.of(
			row("US02079K3059", "Alphabet A", "GOOGL"),
			row("US19260Q1076", "Coinbase Global A", "COIN"),
			row("US30303M1027", "Meta Platforms A", "META"),
			row("US38268T1034", "GoPro", "GPRO"),
			row("US4581401001", "Intel Corp", "INTC"),
			row("US4592001014", "IBM", "IBM"),
			row("US60937P1066", "MongoDB A", "MDB"),
			row("US68389X1054", "Oracle", "ORCL"),
			row("US79466L3024", "Salesforce", "CRM"),
			row("US8010561020", "Sanmina Co", "SANM"),
			row("US81762P1021", "ServiceNow", "NOW"),
			row("US90353T1007", "Uber Technologies", "UBER"),
			row("CNE100000296", "BYD Co H", "BYDDY"),
			row("DE000A1EWWW0", "adidas", "ADDYY"),
			row("IE00BKVD2N49", "Seagate Technology Hldgs", "STX"),
			row("KYG070341048", "Baidu A", "BIDU"),
			row("KYG9830T1067", "Xiaomi", "XIACY"),
			row("US6837121036", "Opendoor Technologies", "OPEN"),
			row("US7223041028", "Pinduoduo ADR A", "PDD"),
			row("US78392B2060", "SK HYNIX INC.", "SKHY"),
			row("CA1366351098", "Canadian Solar", "CSIQ"),
			row("CA53229C1077", "Lightspeed Commerce", "LSPD"),
			row("CA82509L1076", "Shopify A", "SHOP"),
			row("DE0005552004", "DHL", "DHLGY"),
			row("DE0005557508", "Deutsche Telekom", "DTEGY"),
			row("DE0006969603", "PUMA", "PMMAF"),
			row("DE0007030009", "Rheinmetall", "RNMBY"),
			row("DE000ZAL1111", "Zalando", "ZLNDY"),
			row("GB00B7KR2P84", "EasyJet", "ESYJY"),
			row("GB00BP6MXD84", "Shell", "SHEL"),
			row("HK0992009065", "Lenovo Group", "LNVGY"),
			muted("IE000IVNQZ81", "TE Connectivity", "TEL", "muted on request, 11.08.2026 — watched but never alerts"),
			row("IE00BYTBXV33", "Ryanair Holdings", "RYAAY"),
			row("JP3435000009", "Sony Group", "SONY"),
			row("JP3633400001", "Toyota Motor", "TOYOF"),
			row("JP3732000009", "SoftBank", "SFTBY"),
			row("JP3818000006", "Fujitsu", "FJTSY"),
			row("JP3866800000", "Panasonic Holdings", "PCRFF"),
			row("KYG017191142", "Alibaba Group Hldg", "BABA"),
			row("NL0000235190", "Airbus", "EADSY"),
			row("NL0010273215", "ASML Holding", "ASML"),
			row("US00724F1012", "Adobe", "ADBE"),
			row("US00783V1044", "Adyen ADR", "ADYEY"),
			row("US0079031078", "Advanced Micro Devices", "AMD"),
			row("US0231351067", "Amazon.com", "AMZN"),
			row("US0378331005", "Apple", "AAPL"),
			row("US09857L1089", "Booking Holdings", "BKNG"),
			row("US11135F1012", "Broadcom", "AVGO"),
			row("US17275R1023", "Cisco Systems", "CSCO"),
			row("US18915M1071", "Cloudflare A", "NET"),
			row("US20717M1036", "Confluent A", "CFLT"),
			row("US22788C1053", "Crowdstrike Holdings A", "CRWD"),
			row("US23804L1035", "Datadog A", "DDOG"),
			row("US24703L2025", "Dell Technologies C", "DELL"),
			row("US25809K1051", "DoorDash A", "DASH"),
			row("US3364331070", "First Solar", "FSLR"),
			row("US3453708600", "Ford Motor", "F"),
			row("US40434L1052", "HP Inc", "HPQ"),
			row("US4330001060", "Hims & Hers Health A", "HIMS"),
			row("US4435731009", "HubSpot", "HUBS"),
			row("US5949181045", "Microsoft", "MSFT"),
			row("US5951121038", "Micron Technology", "MU"),
			row("US6541061031", "NIKE B", "NKE"),
			row("US67066G1040", "NVIDIA", "NVDA"),
			row("US6792951054", "Okta Inc", "OKTA"),
			row("US69608A1088", "Palantir Technologies", "PLTR"),
			row("US6974351057", "Palo Alto Networks", "PANW"),
			row("US70450Y1038", "PayPal Holdings", "PYPL"),
			row("US7475251036", "Qualcomm", "QCOM"),
			row("US8030542042", "SAP ADR", "SAP"),
			row("US8334451098", "Snowflake A", "SNOW"),
			row("US8740391003", "Taiwan Semiconductor Manufact. ADR", "TSM"),
			row("US88160R1014", "Tesla", "TSLA"),
			row("US8969452015", "Tripadvisor", "TRIP"),
			row("US91324P1021", "UnitedHealth Group", "UNH"),
			row("US9224751084", "Veeva System", "VEEV"),
			row("US92826C8394", "Visa", "V"),
			row("US98980G1022", "Zscaler", "ZS"));
}
