package capital.scalable.agent.reports.service;

import capital.scalable.agent.reports.model.ReportDocument;
import capital.scalable.agent.research.entity.ResearchEntity;

/** The stored model-backed briefs as documents, and the portfolio they are about as it stands now. */
public interface BriefDocuments {

	ReportDocument market(ResearchEntity stored);

	/** What one run found, with that day's price moves: nothing in it is as of now. */
	ReportDocument portfolio(ResearchEntity stored);

	/** The account as last read, with no research and no date to choose. */
	ReportDocument overview();
}
