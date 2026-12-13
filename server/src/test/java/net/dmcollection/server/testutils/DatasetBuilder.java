package net.dmcollection.server.testutils;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import tools.jackson.databind.json.JsonMapper;

/**
 * Builds small card-data v3 files for import tests. Rows are plain maps keyed by column name, so
 * tests can also write unknown fields or malformed data.
 *
 * <p>{@link #base()} holds three cards (ids 1-3) with one side each (card side id = card id) and
 * one printing each (printing id = printing side id = card id). The builder is mutable: write one
 * version, change it, write the next.
 */
public class DatasetBuilder {

  public static final List<String> TABLES =
      List.of(
          "set_group",
          "product_type",
          "card_set",
          "rarity",
          "card_type",
          "race",
          "soul",
          "illustrator",
          "card",
          "card_side",
          "card_side_card_type",
          "card_side_race",
          "card_side_soul",
          "card_civ_group",
          "ability",
          "printing",
          "printing_side",
          "printing_side_ability");

  private static final Map<String, List<String>> KEYS =
      Map.of(
          "card_side_card_type", List.of("card_side_id", "card_type_id"),
          "card_side_race", List.of("card_side_id", "race_id"),
          "card_side_soul", List.of("card_side_id", "soul_id"),
          "printing_side_ability", List.of("printing_side_id", "ability_id", "position"));

  private static final JsonMapper MAPPER = JsonMapper.builder().build();

  private String formatVersion = "3.0.0";
  private String dataVersion = "2026-12-01";
  private final Map<String, List<Map<String, Object>>> tables = new LinkedHashMap<>();
  private final List<Map<String, Object>> redirects = new ArrayList<>();
  private final Map<String, Object> extraFields = new LinkedHashMap<>();

  public DatasetBuilder() {
    TABLES.forEach(t -> tables.put(t, new ArrayList<>()));
  }

  /** Lookups plus the cards "Card A", "Card B", "Card C" (ids 1-3), each with one printing. */
  public static DatasetBuilder base() {
    DatasetBuilder b = new DatasetBuilder();
    b.put("product_type", row("id", 1, "name", "expansion"));
    b.put(
        "card_set",
        row(
            "id",
            1,
            "name",
            "DM-01",
            "code",
            "dm01",
            "release_date",
            "2002-05-30",
            "product_type_id",
            1,
            "set_group_id",
            null));
    b.put("rarity", row("id", 1, "name", "C", "sort_order", 1));
    b.put("rarity", row("id", 2, "name", "R", "sort_order", 3));
    b.put("card_type", row("id", 1, "name", "クリーチャー"));
    b.put("race", row("id", 1, "name", "ガーディアン"));
    b.put("illustrator", row("id", 1, "name", "Illustrator"));
    b.put("ability", row("id", 1, "text", "ブロッカー", "search_text", "ブロッカー"));
    b.card(1, "Card A");
    b.card(2, "Card B");
    b.card(3, "Card C");
    b.printing(1, 1);
    b.printing(2, 2);
    b.printing(3, 3);
    return b;
  }

  /** A card with one side (id = card id), a card type, a race and a civ group (id = card id). */
  public DatasetBuilder card(int id, String name) {
    put(
        "card",
        row(
            "id",
            id,
            "name",
            name,
            "is_twinpact",
            false,
            "deck_zone",
            "main",
            "sort_cost",
            5,
            "sort_power",
            5000,
            "sort_power_modifier",
            1,
            "sort_civilization",
            List.of(1)));
    put(
        "card_side",
        row(
            "id",
            id,
            "card_id",
            id,
            "side_order",
            0,
            "name",
            name,
            "name_reading",
            null,
            "name_ruby",
            null,
            "cost",
            5,
            "cost_is_infinity",
            false,
            "power",
            5000,
            "power_is_infinity",
            false,
            "power_modifier",
            "none",
            "civilization_ids",
            List.of(1)));
    put("card_side_card_type", row("card_side_id", id, "card_type_id", 1, "position", 0));
    put("card_side_race", row("card_side_id", id, "race_id", 1, "position", 0));
    put(
        "card_civ_group",
        row(
            "id",
            id,
            "card_id",
            id,
            "civilization_ids",
            List.of(1),
            "includes_colorless_side",
            false));
    return this;
  }

  /** Removes a card added with {@link #card} and its side rows. */
  public DatasetBuilder removeCard(int id) {
    remove("card", id);
    remove("card_side", id);
    tables.get("card_side_card_type").removeIf(r -> Objects.equals(r.get("card_side_id"), id));
    tables.get("card_side_race").removeIf(r -> Objects.equals(r.get("card_side_id"), id));
    remove("card_civ_group", id);
    return this;
  }

  /**
   * A printing {@code dm01-<id>} of the card with one printing side (id = printing id) on the
   * card's side {@code cardId} with ability 1.
   */
  public DatasetBuilder printing(int id, int cardId) {
    String dmId = "dm01-%03d".formatted(id);

    put(
        "printing",
        row(
            "id",
            id,
            "dm_id",
            dmId,
            "takaratomy_id",
            dmId,
            "card_id",
            cardId,
            "set_id",
            1,
            "collector_number",
            id + "/110",
            "rarity_id",
            1,
            "illustrator_id",
            1));
    put(
        "printing_side",
        row(
            "id",
            id,
            "printing_id",
            id,
            "card_side_id",
            cardId,
            "flavor_text",
            null,
            "image_filename",
            dmId + ".jpg"));
    put(
        "printing_side_ability",
        row("printing_side_id", id, "ability_id", 1, "position", 0, "indent_level", 0));
    return this;
  }

  /** Removes a printing added with {@link #printing} and its side rows. */
  public DatasetBuilder removePrinting(int id) {
    remove("printing", id);
    remove("printing_side", id);
    tables
        .get("printing_side_ability")
        .removeIf(r -> Objects.equals(r.get("printing_side_id"), id));
    return this;
  }

  /** Inserts the row, or replaces the row with the same key. */
  public DatasetBuilder put(String table, Map<String, Object> row) {
    List<Map<String, Object>> rows = tables.computeIfAbsent(table, _ -> new ArrayList<>());
    List<String> key = KEYS.getOrDefault(table, List.of("id"));
    rows.removeIf(r -> key.stream().allMatch(k -> Objects.equals(r.get(k), row.get(k))));
    rows.add(new LinkedHashMap<>(row));
    return this;
  }

  /** Sets a column of the row with the given id. */
  public DatasetBuilder set(String table, int id, String column, Object value) {
    find(table, id).put(column, value);
    return this;
  }

  public Map<String, Object> find(String table, int id) {
    return tables.get(table).stream()
        .filter(r -> Objects.equals(r.get("id"), id))
        .findFirst()
        .orElseThrow(() -> new IllegalArgumentException("No " + table + " row " + id));
  }

  public DatasetBuilder remove(String table, int id) {
    tables.get(table).removeIf(r -> Objects.equals(r.get("id"), id));
    return this;
  }

  /** Leaves the table out of the file entirely. */
  public DatasetBuilder withoutTable(String table) {
    tables.remove(table);
    return this;
  }

  public DatasetBuilder redirect(String table, int fromId, int toId) {
    redirects.add(row("table", table, "from_id", fromId, "to_id", toId, "since", dataVersion));
    return this;
  }

  public DatasetBuilder formatVersion(String formatVersion) {
    this.formatVersion = formatVersion;
    return this;
  }

  public DatasetBuilder dataVersion(String dataVersion) {
    this.dataVersion = dataVersion;
    return this;
  }

  /** An additional top-level field. */
  public DatasetBuilder extraField(String name, Object value) {
    extraFields.put(name, value);
    return this;
  }

  /** Writes the dataset to a new file in {@code dir}. */
  public Path write(Path dir) {
    Map<String, Object> root = new LinkedHashMap<>();
    root.put("format_version", formatVersion);
    root.put("data_version", dataVersion);
    Map<String, Object> nextIds = new LinkedHashMap<>();
    tables.forEach((table, rows) -> {
      if (!KEYS.containsKey(table)) {
        int max = rows.stream().mapToInt(r -> (Integer) r.get("id")).max().orElse(0);
        nextIds.put(table, max + 1);
      }
    });
    root.put("next_ids", nextIds);
    root.put("tables", tables);
    root.put("redirects", redirects);
    root.putAll(extraFields);
    try {
      Path file = Files.createTempFile(dir, "card-data-", ".json");
      Files.writeString(file, MAPPER.writeValueAsString(root));
      return file;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** A row from alternating column names and values; values may be null. */
  public static Map<String, Object> row(Object... namesAndValues) {
    Map<String, Object> row = new LinkedHashMap<>();
    for (int i = 0; i < namesAndValues.length; i += 2) {
      row.put((String) namesAndValues[i], namesAndValues[i + 1]);
    }
    return row;
  }
}
