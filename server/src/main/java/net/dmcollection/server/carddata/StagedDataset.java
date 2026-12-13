package net.dmcollection.server.carddata;

import java.util.List;
import java.util.Map;

/**
 * A card-data file whose tables have been copied into staging tables.
 *
 * @param formatVersion the file's {@code format_version}
 * @param dataVersion the file's {@code data_version}
 * @param stages the staging table of each card_data table, by table name
 * @param redirects all redirects in the file
 */
record StagedDataset(
    String formatVersion,
    String dataVersion,
    Map<String, TableMerger.Stage> stages,
    List<Redirect> redirects) {}
