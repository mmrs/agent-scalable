package capital.scalable.agent.ingest.model;

/** Published once a dataset's new copy is stored, so an open console page can read it at once. */
public record DataStored(IngestDataset dataset) {
}
