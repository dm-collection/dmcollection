package net.dmcollection.server.carddata;

import static net.dmcollection.server.jooq.generated.card_data.CardData.CARD_DATA;
import static net.dmcollection.server.jooq.generated.card_data.Tables.CARD;
import static net.dmcollection.server.jooq.generated.card_data.Tables.PRINTING;
import static net.dmcollection.server.jooq.generated.public_.Tables.CARD_PRIVATE_TAG;
import static net.dmcollection.server.jooq.generated.public_.Tables.COLLECTION_ENTRY;
import static net.dmcollection.server.jooq.generated.public_.Tables.COLLECTION_HISTORY_ENTRY;
import static net.dmcollection.server.jooq.generated.public_.Tables.DECK_VERSION_ENTRY;
import static net.dmcollection.server.jooq.generated.public_.Tables.PRINTING_PRIVATE_TAG;
import static net.dmcollection.server.jooq.generated.public_.Tables.WISHLIST_ENTRY;
import static org.jooq.impl.DSL.any;
import static org.jooq.impl.DSL.count;
import static org.jooq.impl.DSL.field;
import static org.jooq.impl.DSL.name;
import static org.jooq.impl.DSL.select;
import static org.jooq.impl.DSL.table;
import static org.jooq.impl.DSL.val;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.jooq.DSLContext;
import org.jooq.Field;
import org.jooq.Record;
import org.jooq.Table;
import org.jooq.TableField;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * One-time adoption of the card-data v3 ids by a database whose card data was imported before v3.
 *
 * <p>Before v3, {@code card_data} ids were assigned by the database, so they don't match the ids of
 * the dataset, and user data references them. This runs inside the first v3 import (no {@code
 * card_data_import} row, but cards exist), after staging and with constraints deferred:
 *
 * <ol>
 *   <li>map the printings to the dataset by {@code dm_id}
 *   <li>map the cards to the dataset by name. Failing that, a card goes to the dataset card held by
 *       most of its printings: its own, plus those named in deck and wishlist entries for it. That
 *       resolves cards orphaned by renames the old importer missed
 *   <li>abort with a report if an unmapped card or printing is referenced by user data
 *   <li>merge cards that map to the same dataset card
 *   <li>delete the other {@code card_data} tables and the unmapped cards and printings. The import
 *       refills them with dataset ids
 *   <li>change the card and printing ids to the dataset ids. {@code ON UPDATE CASCADE} carries the
 *       change into the user tables
 * </ol>
 *
 * After the upserts, {@link #alignEntryCards()} sets the card of each deck and wishlist entry to
 * the card of its printing.
 *
 * <p>Ships with dmcollection 2.0.0. Remove it with dmcollection 3.0.0.
 */
@Component
class LegacyIdAdoption {

  private static final Logger log = LoggerFactory.getLogger(LegacyIdAdoption.class);

  /** Unresolved rows listed in the exception message; the log lists all of them. */
  private static final int REPORT_LIMIT = 20;

  private static final List<TableField<?, Integer>> CARD_REFERENCES =
      List.of(DECK_VERSION_ENTRY.CARD_ID, WISHLIST_ENTRY.CARD_ID, CARD_PRIVATE_TAG.CARD_ID);

  private static final List<TableField<?, Integer>> PRINTING_REFERENCES =
      List.of(
          COLLECTION_ENTRY.PRINTING_ID,
          COLLECTION_HISTORY_ENTRY.PRINTING_ID,
          DECK_VERSION_ENTRY.PRINTING_ID,
          WISHLIST_ENTRY.PRINTING_ID,
          PRINTING_PRIVATE_TAG.PRINTING_ID);

  private final DSLContext db;
  private final RedirectApplier redirectApplier;

  LegacyIdAdoption(DSLContext db, RedirectApplier redirectApplier) {
    this.db = db;
    this.redirectApplier = redirectApplier;
  }

  /**
   * Gives the existing cards and printings their dataset ids and clears the other {@code card_data}
   * tables. Constraints inside {@code card_data} must be deferred.
   *
   * @param stages the staging tables of the import, by table name
   * @throws CardDataImportException if user data references a card or printing that can't be mapped
   *     to the dataset
   */
  void adopt(Map<String, TableMerger.Stage> stages) {
    TableMerger.Stage cardStage = stages.get(CARD.getName());
    TableMerger.Stage printingStage = stages.get(PRINTING.getName());

    // legacy printing id -> dataset printing id
    Field<Integer> stagedPrintingId = printingStage.field(PRINTING.ID);
    Map<Integer, Integer> printingIds =
        db.select(PRINTING.ID, stagedPrintingId)
            .from(PRINTING)
            .join(printingStage.table())
            .on(printingStage.field(PRINTING.DM_ID).eq(PRINTING.DM_ID))
            .fetchMap(PRINTING.ID, stagedPrintingId);
    Field<Integer> stagedPrintingCardId = printingStage.field(PRINTING.CARD_ID);
    Map<Integer, Integer> stagedPrintingCards =
        db.select(stagedPrintingId, stagedPrintingCardId)
            .from(printingStage.table())
            .fetchMap(stagedPrintingId, stagedPrintingCardId);

    // legacy card id -> dataset card id
    Field<Integer> stagedCardId = cardStage.field(CARD.ID);
    Map<Integer, Integer> cardsByName =
        db.select(CARD.ID, stagedCardId)
            .from(CARD)
            .join(cardStage.table())
            .on(cardStage.field(CARD.NAME).eq(CARD.NAME))
            .fetchMap(CARD.ID, stagedCardId);
    Map<Integer, Integer> cardsByPrintings =
        cardsByPrintings(cardsByName.keySet(), printingIds, stagedPrintingCards);
    Map<Integer, Integer> cardIds = new TreeMap<>(cardsByName);
    cardIds.putAll(cardsByPrintings);

    Map<Integer, String> legacyCards =
        db.select(CARD.ID, CARD.NAME).from(CARD).fetchMap(CARD.ID, CARD.NAME);
    Map<Integer, String> legacyPrintings =
        db.select(PRINTING.ID, PRINTING.DM_ID).from(PRINTING).fetchMap(PRINTING.ID, PRINTING.DM_ID);
    Set<Integer> unresolvedCards = new TreeSet<>(legacyCards.keySet());
    unresolvedCards.removeAll(cardIds.keySet());
    Set<Integer> unresolvedPrintings = new TreeSet<>(legacyPrintings.keySet());
    unresolvedPrintings.removeAll(printingIds.keySet());
    checkUnreferenced(unresolvedCards, legacyCards, unresolvedPrintings, legacyPrintings);

    // Merge cards that map to the same dataset card into one legacy card.
    Map<Integer, List<Integer>> byDatasetCard = new TreeMap<>();
    cardIds.forEach((legacy, dataset) ->
        byDatasetCard.computeIfAbsent(dataset, _ -> new ArrayList<>()).add(legacy));
    Set<Integer> mergedCards = new TreeSet<>();
    byDatasetCard.forEach((dataset, legacyIds) -> {
      if (legacyIds.size() < 2) {
        return;
      }
      int keeper =
          legacyIds.stream()
              .filter(cardsByName::containsKey)
              .findFirst()
              .orElse(legacyIds.getFirst());
      for (int other : legacyIds) {
        if (other != keeper) {
          redirectApplier.mergeCard(other, keeper);
          mergedCards.add(other);
          log.info(
              "Merged legacy card {} '{}' into {} '{}' (dataset card {})",
              other,
              legacyCards.get(other),
              keeper,
              legacyCards.get(keeper),
              dataset);
        }
      }
    });
    mergedCards.forEach(cardIds::remove);

    // The other tables hold no user references; the import refills them with dataset ids.
    // DELETE, not TRUNCATE: that would need CASCADE, which reaches the user tables.
    for (Table<?> table : CARD_DATA.getTables()) {
      if (!table.getName().equals(CARD.getName()) && !table.getName().equals(PRINTING.getName())) {
        db.deleteFrom(table).execute();
      }
    }

    Set<Integer> deletedCards = new TreeSet<>(unresolvedCards);
    deletedCards.addAll(mergedCards);
    int printingsDeleted = deleteIds(PRINTING, PRINTING.ID, unresolvedPrintings);
    int cardsDeleted = deleteIds(CARD, CARD.ID, deletedCards);
    if (!unresolvedCards.isEmpty() || !unresolvedPrintings.isEmpty()) {
      log.info(
          "Deleted unreferenced legacy cards {} and printings {} that are not in the card data",
          unresolvedCards.stream().map(id -> id + " '" + legacyCards.get(id) + "'").toList(),
          unresolvedPrintings.stream().map(id -> id + " " + legacyPrintings.get(id)).toList());
    }

    int cardsRemapped = remap(CARD, CARD.ID, cardIds);
    int printingsRemapped = remap(PRINTING, PRINTING.ID, printingIds);

    log.info(
        "Adopted the card data ids: cards {} by name, {} by printings, {} merged, {} deleted, {}"
            + " renumbered; printings {} by dm_id, {} deleted, {} renumbered",
        cardsByName.size(),
        cardsByPrintings.size(),
        mergedCards.size(),
        cardsDeleted,
        cardsRemapped,
        printingIds.size(),
        printingsDeleted,
        printingsRemapped);
  }

  /**
   * Sets the card of every deck and wishlist entry to the card of its printing, summing the
   * quantities of entries that become equal. Runs after the upserts, so cards and printings hold
   * the dataset values.
   */
  void alignEntryCards() {
    int aligned =
        alignEntryCards(
            DECK_VERSION_ENTRY,
            DECK_VERSION_ENTRY.ID,
            DECK_VERSION_ENTRY.QUANTITY,
            DECK_VERSION_ENTRY.CARD_ID,
            DECK_VERSION_ENTRY.PRINTING_ID,
            List.of(
                DECK_VERSION_ENTRY.DECK_VERSION_ID,
                DECK_VERSION_ENTRY.CARD_ID,
                DECK_VERSION_ENTRY.PRINTING_ID));
    aligned +=
        alignEntryCards(
            WISHLIST_ENTRY,
            WISHLIST_ENTRY.ID,
            WISHLIST_ENTRY.QUANTITY,
            WISHLIST_ENTRY.CARD_ID,
            WISHLIST_ENTRY.PRINTING_ID,
            List.of(
                WISHLIST_ENTRY.WISHLIST_ID, WISHLIST_ENTRY.CARD_ID, WISHLIST_ENTRY.PRINTING_ID));
    if (aligned > 0) {
      log.info("Set the card of {} deck/wishlist entries to the card of their printing", aligned);
    }
  }

  private <R extends Record> int alignEntryCards(
      Table<R> table,
      TableField<R, Integer> idField,
      TableField<R, Integer> quantityField,
      TableField<R, Integer> cardIdField,
      TableField<R, Integer> printingIdField,
      List<? extends TableField<R, ?>> uniqueKey) {
    Map<Integer, Integer> misaligned =
        db.select(idField, PRINTING.CARD_ID)
            .from(table)
            .join(PRINTING)
            .on(PRINTING.ID.eq(printingIdField))
            .where(cardIdField.ne(PRINTING.CARD_ID))
            .orderBy(idField)
            .fetchMap(idField, PRINTING.CARD_ID);
    misaligned.forEach((rowId, cardId) ->
        redirectApplier.mergeQuantityEntries(
            table,
            idField,
            quantityField,
            idField.eq(rowId),
            Map.of(cardIdField, cardId),
            uniqueKey));
    return misaligned.size();
  }

  /**
   * Maps the cards not in {@code resolved} to the dataset card that most of their printings belong
   * to. Their printings are their own plus those named in deck and wishlist entries for them. A tie
   * leaves the card unmapped.
   */
  private Map<Integer, Integer> cardsByPrintings(
      Set<Integer> resolved,
      Map<Integer, Integer> printingIds,
      Map<Integer, Integer> stagedPrintingCards) {
    Map<Integer, Map<Integer, Integer>> votes = new TreeMap<>();
    db.select(PRINTING.CARD_ID, PRINTING.ID)
        .from(PRINTING)
        .union(
            select(DECK_VERSION_ENTRY.CARD_ID, DECK_VERSION_ENTRY.PRINTING_ID)
                .from(DECK_VERSION_ENTRY)
                .where(DECK_VERSION_ENTRY.PRINTING_ID.isNotNull()))
        .union(
            select(WISHLIST_ENTRY.CARD_ID, WISHLIST_ENTRY.PRINTING_ID)
                .from(WISHLIST_ENTRY)
                .where(WISHLIST_ENTRY.PRINTING_ID.isNotNull()))
        .forEach(r -> {
          int legacyCard = r.value1();
          Integer printing = printingIds.get(r.value2());
          if (resolved.contains(legacyCard) || printing == null) {
            return;
          }
          votes
              .computeIfAbsent(legacyCard, _ -> new HashMap<>())
              .merge(stagedPrintingCards.get(printing), 1, Integer::sum);
        });

    Map<Integer, Integer> result = new TreeMap<>();
    votes.forEach((legacyCard, counts) -> {
      int max = counts.values().stream().max(Integer::compare).orElseThrow();
      List<Integer> winners =
          counts.entrySet().stream()
              .filter(e -> e.getValue() == max)
              .map(Map.Entry::getKey)
              .toList();
      if (winners.size() == 1) {
        result.put(legacyCard, winners.getFirst());
      } else {
        log.warn(
            "Legacy card {} has printings of the dataset cards {} equally often",
            legacyCard,
            winners);
      }
    });
    return result;
  }

  private void checkUnreferenced(
      Set<Integer> unresolvedCards,
      Map<Integer, String> legacyCards,
      Set<Integer> unresolvedPrintings,
      Map<Integer, String> legacyPrintings) {
    List<String> report = new ArrayList<>();
    references(unresolvedCards, CARD_REFERENCES)
        .forEach((id, refs) -> report.add("card " + id + " '" + legacyCards.get(id) + "' " + refs));
    references(unresolvedPrintings, PRINTING_REFERENCES)
        .forEach((id, refs) ->
            report.add("printing " + id + " " + legacyPrintings.get(id) + " " + refs));
    if (report.isEmpty()) {
      return;
    }
    log.error(
        "User data references {} legacy cards/printings that are not in the card data:\n  {}",
        report.size(),
        String.join("\n  ", report));
    throw new CardDataImportException(
        "Cannot adopt the card data ids: user data references "
            + report.size()
            + " cards/printings that are not in the card data: "
            + String.join(", ", report.subList(0, Math.min(report.size(), REPORT_LIMIT)))
            + (report.size() > REPORT_LIMIT ? ", …" : ""));
  }

  /** The number of rows referencing each of the ids, per referencing table, for referenced ids. */
  private Map<Integer, Map<String, Integer>> references(
      Collection<Integer> ids, List<TableField<?, Integer>> referencingFields) {
    Map<Integer, Map<String, Integer>> references = new TreeMap<>();
    if (ids.isEmpty()) {
      return references;
    }
    Integer[] idArray = ids.toArray(Integer[]::new);
    for (TableField<?, Integer> field : referencingFields) {
      db.select(field, count())
          .from(field.getTable())
          .where(field.eq(any(idArray)))
          .groupBy(field)
          .forEach(r ->
              references
                  .computeIfAbsent(r.value1(), _ -> new TreeMap<>())
                  .put(field.getTable().getName(), r.value2()));
    }
    return references;
  }

  private int deleteIds(Table<?> table, Field<Integer> idField, Collection<Integer> ids) {
    if (ids.isEmpty()) {
      return 0;
    }
    return db.deleteFrom(table).where(idField.eq(any(ids.toArray(Integer[]::new)))).execute();
  }

  /**
   * Changes the ids from the keys of {@code ids} to its values. Two passes through negative ids, so
   * an id is never taken by two rows at once.
   *
   * @return the number of rows whose id changed
   */
  private <R extends Record> int remap(
      Table<R> table, TableField<R, Integer> idField, Map<Integer, Integer> ids) {
    List<Integer> oldIds = new ArrayList<>();
    List<Integer> newIds = new ArrayList<>();
    ids.forEach((oldId, newId) -> {
      if (!oldId.equals(newId)) {
        oldIds.add(oldId);
        newIds.add(newId);
      }
    });
    if (oldIds.isEmpty()) {
      return 0;
    }
    Field<Integer> oldId = field(name("m", "old_id"), Integer.class);
    Field<Integer> newId = field(name("m", "new_id"), Integer.class);
    Table<?> map =
        table(
                "unnest({0}, {1})",
                val(oldIds.toArray(Integer[]::new)), val(newIds.toArray(Integer[]::new)))
            .as("m", "old_id", "new_id");
    int remapped =
        db.update(table).set(idField, newId.neg()).from(map).where(idField.eq(oldId)).execute();
    db.update(table).set(idField, idField.neg()).where(idField.lt(0)).execute();
    return remapped;
  }
}
