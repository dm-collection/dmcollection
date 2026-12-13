package net.dmcollection.server.carddata;

import static net.dmcollection.server.jooq.generated.card_data.CardData.CARD_DATA;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jooq.Table;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads a card-data v3 file and copies each table array into a staging table.
 *
 * <p>Only the tables of the {@code card_data} schema are read: other arrays in {@code tables} and
 * other top-level fields, such as {@code next_ids}, are ignored.
 */
@Component
class DatasetStager {

  static final int SUPPORTED_MAJOR_VERSION = 3;

  private static final TypeReference<List<Redirect>> REDIRECTS = new TypeReference<>() {};

  private final JsonMapper jsonMapper;
  private final TableMerger tableMerger;

  DatasetStager(JsonMapper jsonMapper, TableMerger tableMerger) {
    this.jsonMapper = jsonMapper;
    this.tableMerger = tableMerger;
  }

  StagedDataset stage(Path file) {
    JsonNode root = jsonMapper.readTree(file);

    String formatVersion = requiredString(root, "format_version");
    checkFormatVersion(formatVersion);
    String dataVersion = requiredString(root, "data_version");

    JsonNode tables = root.path("tables");
    Map<String, TableMerger.Stage> stages = new LinkedHashMap<>();
    for (Table<?> table : CARD_DATA.getTables()) {
      JsonNode rows = tables.get(table.getName());
      if (rows == null || !rows.isArray()) {
        throw new CardDataImportException(
            "The card-data file has no array for table " + table.getName());
      }
      TableMerger.Stage stage = tableMerger.createStage(table);
      tableMerger.insert(stage, rows);
      stages.put(table.getName(), stage);
    }

    JsonNode redirectsNode = root.get("redirects");
    List<Redirect> redirects =
        redirectsNode == null ? List.of() : jsonMapper.treeToValue(redirectsNode, REDIRECTS);

    return new StagedDataset(formatVersion, dataVersion, stages, redirects);
  }

  private static String requiredString(JsonNode root, String field) {
    JsonNode value = root.get(field);
    if (value == null || !value.isString()) {
      throw new CardDataImportException("The card-data file has no " + field);
    }
    return value.stringValue();
  }

  private static void checkFormatVersion(String formatVersion) {
    int major;
    try {
      major = Integer.parseInt(formatVersion.split("\\.", -1)[0]);
    } catch (NumberFormatException e) {
      throw new CardDataImportException("Invalid format_version " + formatVersion, e);
    }
    if (major != SUPPORTED_MAJOR_VERSION) {
      throw new CardDataImportException(
          "Unsupported card-data format_version "
              + formatVersion
              + ", expected "
              + SUPPORTED_MAJOR_VERSION
              + ".x.x");
    }
  }
}
