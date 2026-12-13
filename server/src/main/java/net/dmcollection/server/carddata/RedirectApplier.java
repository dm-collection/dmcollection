package net.dmcollection.server.carddata;

import static net.dmcollection.server.jooq.generated.card_data.Tables.CARD;
import static net.dmcollection.server.jooq.generated.card_data.Tables.PRINTING;
import static net.dmcollection.server.jooq.generated.public_.Tables.CARD_PRIVATE_TAG;
import static net.dmcollection.server.jooq.generated.public_.Tables.COLLECTION_ENTRY;
import static net.dmcollection.server.jooq.generated.public_.Tables.COLLECTION_HISTORY_ENTRY;
import static net.dmcollection.server.jooq.generated.public_.Tables.DECK_VERSION_ENTRY;
import static net.dmcollection.server.jooq.generated.public_.Tables.PRINTING_PRIVATE_TAG;
import static net.dmcollection.server.jooq.generated.public_.Tables.WISHLIST_ENTRY;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.jooq.Condition;
import org.jooq.DSLContext;
import org.jooq.Field;
import org.jooq.Record;
import org.jooq.Table;
import org.jooq.TableField;
import org.jooq.impl.DSL;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Moves user data from a removed {@code card}/{@code printing} id to its successor, as listed in
 * the dataset's redirects.
 *
 * <p>Runs after the snapshot has been upserted (so every successor exists) and before rows missing
 * from the snapshot are deleted (so the old rows still exist). Only redirects whose old id still
 * exists in {@code card_data} are applied; the old rows are deleted afterward, which makes applying
 * the cumulative redirect list idempotent. Chains ({@code a → b → c}) are followed to their end.
 */
@Component
class RedirectApplier {

  private static final Logger log = LoggerFactory.getLogger(RedirectApplier.class);

  private final DSLContext db;

  RedirectApplier(DSLContext db) {
    this.db = db;
  }

  /**
   * Applies the redirects.
   *
   * @param stages the staging tables of the import, by table name
   * @return the number of redirects applied
   */
  int apply(List<Redirect> redirects, Map<String, TableMerger.Stage> stages) {
    Map<String, Map<Integer, Integer>> byTable = new HashMap<>();
    for (Redirect redirect : redirects) {
      if (!redirect.table().equals(CARD.getName())
          && !redirect.table().equals(PRINTING.getName())) {
        log.warn("Ignoring redirect for unsupported table {}", redirect.table());
        continue;
      }
      Integer previous =
          byTable
              .computeIfAbsent(redirect.table(), _ -> new HashMap<>())
              .putIfAbsent(redirect.fromId(), redirect.toId());
      if (previous != null && previous != redirect.toId()) {
        throw new CardDataImportException(
            "Conflicting redirects for "
                + redirect.table()
                + " "
                + redirect.fromId()
                + ": "
                + previous
                + " and "
                + redirect.toId());
      }
    }

    int applied = 0;

    Map<Integer, Integer> cardRedirects = byTable.getOrDefault(CARD.getName(), Map.of());
    if (!cardRedirects.isEmpty()) {
      Set<Integer> stagedCards = stagedCardIds(stages.get(CARD.getName()));
      for (int from : existing(CARD, CARD.ID, cardRedirects.keySet())) {
        int to = resolve(CARD.getName(), from, cardRedirects, stagedCards);
        mergeCard(from, to);
        log.info("Redirected card {} to {}", from, to);
        applied++;
      }
    }

    Map<Integer, Integer> printingRedirects = byTable.getOrDefault(PRINTING.getName(), Map.of());
    if (!printingRedirects.isEmpty()) {
      Map<Integer, Integer> stagedPrintingCards =
          stagedPrintingCards(stages.get(PRINTING.getName()));
      for (int from : existing(PRINTING, PRINTING.ID, printingRedirects.keySet())) {
        int to = resolve(PRINTING.getName(), from, printingRedirects, stagedPrintingCards.keySet());
        mergePrinting(from, to, stagedPrintingCards.get(to));
        log.info("Redirected printing {} to {}", from, to);
        applied++;
      }
    }
    return applied;
  }

  /** Follows the redirects from {@code from} to an id that is part of the snapshot. */
  private static int resolve(
      String table, int from, Map<Integer, Integer> redirects, Set<Integer> staged) {
    if (staged.contains(from)) {
      throw new CardDataImportException(
          "Redirected " + table + " " + from + " is still part of the card data");
    }
    Set<Integer> seen = new LinkedHashSet<>();
    int current = from;
    while (redirects.containsKey(current)) {
      if (!seen.add(current)) {
        throw new CardDataImportException("Redirect cycle for " + table + ": " + seen);
      }
      current = redirects.get(current);
    }
    if (!staged.contains(current)) {
      throw new CardDataImportException(
          "Redirect target "
              + table
              + " "
              + current
              + " (from "
              + from
              + ") is not in the card data");
    }
    return current;
  }

  /** The ids among {@code ids} that exist in the table, in ascending order. */
  private Set<Integer> existing(Table<?> table, Field<Integer> idField, Set<Integer> ids) {
    return new TreeSet<>(db.select(idField).from(table).where(idField.in(ids)).fetch(idField));
  }

  private Set<Integer> stagedCardIds(TableMerger.Stage stage) {
    Field<Integer> id = stage.field(CARD.ID);
    return new HashSet<>(db.select(id).from(stage.table()).fetch(id));
  }

  private Map<Integer, Integer> stagedPrintingCards(TableMerger.Stage stage) {
    Field<Integer> id = stage.field(PRINTING.ID);
    Field<Integer> cardId = stage.field(PRINTING.CARD_ID);
    return db.select(id, cardId).from(stage.table()).fetchMap(id, cardId);
  }

  /** Moves the user data of card {@code oldCardId} to {@code survivorCardId}. */
  private void mergeCard(int oldCardId, int survivorCardId) {
    // card_private_tag (PK: card_id, private_tag_id)
    db.deleteFrom(CARD_PRIVATE_TAG)
        .where(CARD_PRIVATE_TAG.CARD_ID.eq(oldCardId))
        .and(
            CARD_PRIVATE_TAG.PRIVATE_TAG_ID.in(
                db.select(CARD_PRIVATE_TAG.PRIVATE_TAG_ID)
                    .from(CARD_PRIVATE_TAG)
                    .where(CARD_PRIVATE_TAG.CARD_ID.eq(survivorCardId))))
        .execute();
    db.update(CARD_PRIVATE_TAG)
        .set(CARD_PRIVATE_TAG.CARD_ID, survivorCardId)
        .where(CARD_PRIVATE_TAG.CARD_ID.eq(oldCardId))
        .execute();

    // deck_version_entry (UNIQUE: deck_version_id, card_id, printing_id)
    mergeQuantityEntries(
        DECK_VERSION_ENTRY,
        DECK_VERSION_ENTRY.ID,
        DECK_VERSION_ENTRY.QUANTITY,
        DECK_VERSION_ENTRY.CARD_ID.eq(oldCardId),
        Map.of(DECK_VERSION_ENTRY.CARD_ID, survivorCardId),
        List.of(
            DECK_VERSION_ENTRY.DECK_VERSION_ID,
            DECK_VERSION_ENTRY.CARD_ID,
            DECK_VERSION_ENTRY.PRINTING_ID));

    // wishlist_entry (UNIQUE NULLS NOT DISTINCT: wishlist_id, card_id, printing_id)
    mergeQuantityEntries(
        WISHLIST_ENTRY,
        WISHLIST_ENTRY.ID,
        WISHLIST_ENTRY.QUANTITY,
        WISHLIST_ENTRY.CARD_ID.eq(oldCardId),
        Map.of(WISHLIST_ENTRY.CARD_ID, survivorCardId),
        List.of(WISHLIST_ENTRY.WISHLIST_ID, WISHLIST_ENTRY.CARD_ID, WISHLIST_ENTRY.PRINTING_ID));
  }

  private void mergePrinting(int oldPrintingId, int survivorPrintingId, int survivorCardId) {
    // collection_entry (UNIQUE: user_id, printing_id)
    mergeQuantityEntries(
        COLLECTION_ENTRY,
        COLLECTION_ENTRY.ID,
        COLLECTION_ENTRY.QUANTITY,
        COLLECTION_ENTRY.PRINTING_ID.eq(oldPrintingId),
        Map.of(COLLECTION_ENTRY.PRINTING_ID, survivorPrintingId),
        List.of(COLLECTION_ENTRY.USER_ID, COLLECTION_ENTRY.PRINTING_ID));

    db.update(COLLECTION_HISTORY_ENTRY)
        .set(COLLECTION_HISTORY_ENTRY.PRINTING_ID, survivorPrintingId)
        .where(COLLECTION_HISTORY_ENTRY.PRINTING_ID.eq(oldPrintingId))
        .execute();

    // printing_private_tag (PK: printing_id, private_tag_id)
    db.deleteFrom(PRINTING_PRIVATE_TAG)
        .where(PRINTING_PRIVATE_TAG.PRINTING_ID.eq(oldPrintingId))
        .and(
            PRINTING_PRIVATE_TAG.PRIVATE_TAG_ID.in(
                db.select(PRINTING_PRIVATE_TAG.PRIVATE_TAG_ID)
                    .from(PRINTING_PRIVATE_TAG)
                    .where(PRINTING_PRIVATE_TAG.PRINTING_ID.eq(survivorPrintingId))))
        .execute();
    db.update(PRINTING_PRIVATE_TAG)
        .set(PRINTING_PRIVATE_TAG.PRINTING_ID, survivorPrintingId)
        .where(PRINTING_PRIVATE_TAG.PRINTING_ID.eq(oldPrintingId))
        .execute();

    // Deck and wishlist entries name the card as well: it follows the survivor printing.
    Map<TableField<?, ?>, Object> deckValues = new LinkedHashMap<>();
    deckValues.put(DECK_VERSION_ENTRY.PRINTING_ID, survivorPrintingId);
    deckValues.put(DECK_VERSION_ENTRY.CARD_ID, survivorCardId);
    mergeQuantityEntries(
        DECK_VERSION_ENTRY,
        DECK_VERSION_ENTRY.ID,
        DECK_VERSION_ENTRY.QUANTITY,
        DECK_VERSION_ENTRY.PRINTING_ID.eq(oldPrintingId),
        deckValues,
        List.of(
            DECK_VERSION_ENTRY.DECK_VERSION_ID,
            DECK_VERSION_ENTRY.CARD_ID,
            DECK_VERSION_ENTRY.PRINTING_ID));

    Map<TableField<?, ?>, Object> wishlistValues = new LinkedHashMap<>();
    wishlistValues.put(WISHLIST_ENTRY.PRINTING_ID, survivorPrintingId);
    wishlistValues.put(WISHLIST_ENTRY.CARD_ID, survivorCardId);
    mergeQuantityEntries(
        WISHLIST_ENTRY,
        WISHLIST_ENTRY.ID,
        WISHLIST_ENTRY.QUANTITY,
        WISHLIST_ENTRY.PRINTING_ID.eq(oldPrintingId),
        wishlistValues,
        List.of(WISHLIST_ENTRY.WISHLIST_ID, WISHLIST_ENTRY.CARD_ID, WISHLIST_ENTRY.PRINTING_ID));
  }

  /**
   * Re-points the quantity-bearing rows matching {@code match} to {@code newValues}. A row whose
   * new unique key is already taken by another row adds its quantity to that row and is deleted.
   */
  private <R extends Record> void mergeQuantityEntries(
      Table<R> table,
      TableField<R, Integer> idField,
      TableField<R, Integer> quantityField,
      Condition match,
      Map<? extends TableField<?, ?>, ?> newValues,
      List<? extends TableField<R, ?>> uniqueKey) {
    for (R row : db.selectFrom(table).where(match).orderBy(idField).fetch()) {
      int rowId = row.get(idField);
      Condition sameKey = idField.ne(rowId);
      for (TableField<R, ?> keyField : uniqueKey) {
        Object value =
            newValues.containsKey(keyField) ? newValues.get(keyField) : row.get(keyField);
        sameKey = sameKey.and(notDistinct(keyField, value));
      }
      Integer existingId = db.select(idField).from(table).where(sameKey).fetchOne(idField);
      if (existingId != null) {
        db.update(table)
            .set(quantityField, quantityField.plus(row.get(quantityField)))
            .where(idField.eq(existingId))
            .execute();
        db.deleteFrom(table).where(idField.eq(rowId)).execute();
      } else {
        db.update(table).set(newValues).where(idField.eq(rowId)).execute();
      }
    }
  }

  private static <T> Condition notDistinct(Field<T> field, Object value) {
    return field.isNotDistinctFrom(DSL.val(value, field));
  }
}
