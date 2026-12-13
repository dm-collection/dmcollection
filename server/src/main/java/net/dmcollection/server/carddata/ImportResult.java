package net.dmcollection.server.carddata;

import java.util.Map;

/**
 * Outcome of a card-data import.
 *
 * @param skipped true if the file had already been imported (same sha256) and nothing was done
 * @param dataVersion the file's {@code data_version}, null if skipped
 * @param changes the changes per table (card_data tables and {@code card_search}), by table name
 * @param redirectsApplied number of redirects whose old id still existed and was merged
 */
public record ImportResult(
    boolean skipped, String dataVersion, Map<String, TableChanges> changes, int redirectsApplied) {

  static ImportResult skippedImport() {
    return new ImportResult(true, null, Map.of(), 0);
  }

  public boolean hasChanges() {
    return redirectsApplied > 0 || changes.values().stream().anyMatch(c -> !c.isEmpty());
  }
}
