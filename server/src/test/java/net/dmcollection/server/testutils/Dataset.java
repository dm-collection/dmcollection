package net.dmcollection.server.testutils;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * A card-data v3 file from {@code src/test/resources/card-data/} that tests can tweak before
 * writing it out. The edits work on the plain JSON tree, so tests can also write unknown fields or
 * malformed data. {@code next_ids} is left as it is; the importer ignores it.
 *
 * <p>{@code base.json} holds three cards "Card A"-"Card C" (ids 1-3) with one side each (card side
 * id = card id) and one printing each (printing id = printing side id = card id).
 */
public class Dataset {

  private static final JsonMapper MAPPER = JsonMapper.builder().build();

  private final ObjectNode root;

  private Dataset(ObjectNode root) {
    this.root = root;
  }

  /** Loads {@code card-data/<name>} from the test resources. */
  public static Dataset load(String name) {
    try (InputStream is = Dataset.class.getResourceAsStream("/card-data/" + name)) {
      if (is == null) {
        throw new IllegalArgumentException("No dataset " + name);
      }
      return new Dataset((ObjectNode) MAPPER.readTree(is));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  public Dataset formatVersion(String formatVersion) {
    root.put("format_version", formatVersion);
    return this;
  }

  public Dataset dataVersion(String dataVersion) {
    root.put("data_version", dataVersion);
    return this;
  }

  /** Sets a top-level field. */
  public Dataset field(String name, Object value) {
    root.set(name, MAPPER.valueToTree(value));
    return this;
  }

  /** Leaves the table out of the file entirely. */
  public Dataset withoutTable(String table) {
    tables().remove(table);
    return this;
  }

  /** Appends a row, creating the table if it does not exist. */
  public Dataset addRow(String table, Map<String, ?> row) {
    tables().withArrayProperty(table).add(MAPPER.valueToTree(row));
    return this;
  }

  /** Sets a column of the row with the given id. */
  public Dataset set(String table, int id, String column, Object value) {
    JsonNode row =
        tables()
            .withArrayProperty(table)
            .valueStream()
            .filter(r -> r.path("id").asInt() == id)
            .findFirst()
            .orElseThrow(() -> new IllegalArgumentException("No " + table + " row " + id));
    ((ObjectNode) row).set(column, MAPPER.valueToTree(value));
    return this;
  }

  /** Removes the rows whose {@code column} equals {@code value}. */
  public Dataset removeRows(String table, String column, int value) {
    tables().withArrayProperty(table).removeIf(r -> r.path(column).asInt() == value);
    return this;
  }

  /** Removes a printing with its side and side abilities (printing side id = printing id). */
  public Dataset removePrinting(int id) {
    return removeRows("printing", "id", id)
        .removeRows("printing_side", "id", id)
        .removeRows("printing_side_ability", "printing_side_id", id);
  }

  /** Adds a redirect since the current data version. */
  public Dataset redirect(String table, int fromId, int toId) {
    root.withArrayProperty("redirects")
        .add(
            MAPPER.valueToTree(
                Map.of(
                    "table", table,
                    "from_id", fromId,
                    "to_id", toId,
                    "since", root.path("data_version").asString())));
    return this;
  }

  /** Writes the dataset to a new file in {@code dir}. */
  public Path write(Path dir) {
    try {
      Path file = Files.createTempFile(dir, "card-data-", ".json");
      Files.writeString(file, MAPPER.writeValueAsString(root));
      return file;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private ObjectNode tables() {
    return (ObjectNode) root.get("tables");
  }
}
