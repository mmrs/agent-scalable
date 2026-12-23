package capital.scalable.agent.reports.service;

import capital.scalable.agent.reports.model.ReportDocument;
import capital.scalable.agent.research.entity.ResearchEntity;

/** A stored model-backed brief as a document, beside figures read from the stores now. */
public interface BriefDocuments {

	ReportDocument market(ResearchEntity stored);

	/** @param stored the research to show, or null for the figures alone */
	ReportDocument portfolio(ResearchEntity stored);
}
