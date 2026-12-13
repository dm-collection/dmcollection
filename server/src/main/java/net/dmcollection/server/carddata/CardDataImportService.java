package net.dmcollection.server.carddata;

import static net.dmcollection.server.jooq.generated.card_data.Tables.CARD;
import static net.dmcollection.server.jooq.generated.card_data.Tables.CARD_SIDE;
import static net.dmcollection.server.jooq.generated.public_.Tables.CARD_DATA_IMPORT;
import static net.dmcollection.server.jooq.generated.public_.Tables.CARD_SEARCH;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.dmcollection.server.card.internal.query.NameNormalizer;
import net.dmcollection.server.card.internal.query.NameNormalizer.SideName;
import org.jooq.DSLContext;
import org.jooq.exception.IntegrityConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;

/**
 * Imports the card-data v3 dataset ({@code card-data.json}) into the {@code card_data} schema.
 *
 * <p>The file is a complete snapshot with stable ids, so the import makes the {@code card_data}
 * tables equal to it, in one transaction:
 *
 * <ol>
 *   <li>skip if the file's sha256 equals the last import's
 *   <li>stage every table of the file in a temp table ({@link DatasetStager})
 *   <li>on the first import into a database with pre-v3 card data: adopt the dataset ids ({@link
 *       LegacyIdAdoption})
 *   <li>insert and update rows from the stages ({@link TableMerger#upsert})
 *   <li>move user data from redirected cards/printings to their successors ({@link
 *       RedirectApplier})
 *   <li>delete rows missing from the stages ({@link TableMerger#deleteMissing}); deleting a
 *       card/printing that user data still references fails the import
 *   <li>rebuild the app-derived {@code card_search}
 *   <li>record the import in {@code card_data_import}
 * </ol>
 *
 * Constraints inside {@code card_data} are deferred while merging, so table order doesn't matter.
 */
@Service
public class CardDataImportService {

  private static final Logger log = LoggerFactory.getLogger(CardDataImportService.class);

  private final DSLContext dsl;
  private final JsonMapper jsonMapper;
  private final DatasetStager stager;
  private final TableMerger tableMerger;
  private final RedirectApplier redirectApplier;
  private final LegacyIdAdoption legacyIdAdoption;

  public CardDataImportService(
      DSLContext dsl,
      JsonMapper jsonMapper,
      DatasetStager stager,
      TableMerger tableMerger,
      RedirectApplier redirectApplier,
      LegacyIdAdoption legacyIdAdoption) {
    this.dsl = dsl;
    this.jsonMapper = jsonMapper;
    this.stager = stager;
    this.tableMerger = tableMerger;
    this.redirectApplier = redirectApplier;
    this.legacyIdAdoption = legacyIdAdoption;
  }

  @Transactional
  public ImportResult importCardData(Path cardDataFile) {
    String sha256 = sha256(cardDataFile);
    String lastSha256 =
        dsl.select(CARD_DATA_IMPORT.SHA256)
            .from(CARD_DATA_IMPORT)
            .orderBy(CARD_DATA_IMPORT.ID.desc())
            .limit(1)
            .fetchOne(CARD_DATA_IMPORT.SHA256);
    if (sha256.equals(lastSha256)) {
      log.info("Card data {} was already imported (sha256 {}), skipping", cardDataFile, sha256);
      return ImportResult.skippedImport();
    }
    // Ids in card_data predate the v3 dataset and can't be matched by id.
    boolean adoptLegacyIds = lastSha256 == null && dsl.fetchExists(CARD);

    StagedDataset dataset = stager.stage(cardDataFile);
    log.info(
        "Importing card data {} (format {}, sha256 {})",
        dataset.dataVersion(),
        dataset.formatVersion(),
        sha256);

    Map<String, TableChanges> changes = new LinkedHashMap<>();
    dsl.execute("SET CONSTRAINTS ALL DEFERRED");
    if (adoptLegacyIds) {
      log.info("card_data holds pre-v3 ids: adopting the ids of the card data");
      legacyIdAdoption.adopt(dataset.stages());
    }
    dataset.stages().forEach((table, stage) -> changes.put(table, tableMerger.upsert(stage)));
    if (adoptLegacyIds) {
      legacyIdAdoption.alignEntryCards();
    }

    int redirectsApplied = redirectApplier.apply(dataset.redirects(), dataset.stages());

    dataset
        .stages()
        .forEach((table, stage) ->
            changes.merge(table, deleteMissing(table, stage), TableChanges::plus));
    try {
      dsl.execute("SET CONSTRAINTS ALL IMMEDIATE");
    } catch (DataIntegrityViolationException | IntegrityConstraintViolationException e) {
      throw new CardDataImportException("The card data is inconsistent: " + e.getMessage(), e);
    }

    changes.put(CARD_SEARCH.getName(), rebuildCardSearch());

    dsl.insertInto(CARD_DATA_IMPORT)
        .set(CARD_DATA_IMPORT.DATA_VERSION, dataset.dataVersion())
        .set(CARD_DATA_IMPORT.SHA256, sha256)
        .execute();

    changes.forEach((table, c) -> {
      if (!c.isEmpty()) {
        log.info(
            "{}: {} inserted, {} updated, {} deleted",
            table,
            c.inserted(),
            c.updated(),
            c.deleted());
      }
    });
    log.info(
        "Imported card data {}: {} redirects applied", dataset.dataVersion(), redirectsApplied);
    return new ImportResult(false, dataset.dataVersion(), changes, redirectsApplied);
  }

  private TableChanges deleteMissing(String table, TableMerger.Stage stage) {
    try {
      return tableMerger.deleteMissing(stage);
    } catch (DataIntegrityViolationException | IntegrityConstraintViolationException e) {
      throw new CardDataImportException(
          "Rows removed from "
              + table
              + " are still referenced by user data, but have no redirect: "
              + e.getMessage(),
          e);
    }
  }

  /** Rebuilds the normalized names and readings of all cards for name search. */
  private TableChanges rebuildCardSearch() {
    record CardNames(String name, List<SideName> sides) {}
    Map<Integer, CardNames> cards = new LinkedHashMap<>();
    dsl.select(CARD.ID, CARD.NAME, CARD_SIDE.NAME, CARD_SIDE.NAME_READING)
        .from(CARD)
        .leftJoin(CARD_SIDE)
        .on(CARD_SIDE.CARD_ID.eq(CARD.ID))
        .orderBy(CARD.ID, CARD_SIDE.SIDE_ORDER)
        .forEach(r -> {
          CardNames card =
              cards.computeIfAbsent(
                  r.get(CARD.ID), _ -> new CardNames(r.get(CARD.NAME), new ArrayList<>()));
          if (r.get(CARD_SIDE.NAME) != null) {
            card.sides().add(new SideName(r.get(CARD_SIDE.NAME), r.get(CARD_SIDE.NAME_READING)));
          }
        });

    TableMerger.Stage stage = tableMerger.createStage(CARD_SEARCH);
    ArrayNode rows = jsonMapper.createArrayNode();
    for (var entry : cards.entrySet()) {
      rows.addObject()
          .put(CARD_SEARCH.CARD_ID.getName(), entry.getKey())
          .put(CARD_SEARCH.SEARCH_NAME.getName(), NameNormalizer.normalize(entry.getValue().name()))
          .put(
              CARD_SEARCH.SEARCH_READING.getName(),
              NameNormalizer.reading(entry.getValue().sides()));
    }
    tableMerger.insert(stage, rows);
    return tableMerger.upsert(stage).plus(tableMerger.deleteMissing(stage));
  }

  private static String sha256(Path file) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      try (InputStream in = new DigestInputStream(Files.newInputStream(file), digest)) {
        in.transferTo(OutputStream.nullOutputStream());
      }
      return HexFormat.of().formatHex(digest.digest());
    } catch (IOException e) {
      throw new UncheckedIOException("Failed to read card data from " + file, e);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
