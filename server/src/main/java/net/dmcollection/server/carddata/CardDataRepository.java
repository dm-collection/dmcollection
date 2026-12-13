package net.dmcollection.server.carddata;

import static net.dmcollection.server.jooq.generated.Tables.ABILITY;
import static net.dmcollection.server.jooq.generated.Tables.CARD;
import static net.dmcollection.server.jooq.generated.Tables.CARD_CIV_GROUP;
import static net.dmcollection.server.jooq.generated.Tables.CARD_PRIVATE_TAG;
import static net.dmcollection.server.jooq.generated.Tables.CARD_SET;
import static net.dmcollection.server.jooq.generated.Tables.CARD_SIDE;
import static net.dmcollection.server.jooq.generated.Tables.CARD_SIDE_CARD_TYPE;
import static net.dmcollection.server.jooq.generated.Tables.CARD_SIDE_RACE;
import static net.dmcollection.server.jooq.generated.Tables.DECK_VERSION_ENTRY;
import static net.dmcollection.server.jooq.generated.Tables.PRINTING;
import static net.dmcollection.server.jooq.generated.Tables.PRINTING_SIDE;
import static net.dmcollection.server.jooq.generated.Tables.PRINTING_SIDE_ABILITY;
import static net.dmcollection.server.jooq.generated.Tables.RARITY;
import static net.dmcollection.server.jooq.generated.Tables.SET_GROUP;
import static net.dmcollection.server.jooq.generated.Tables.WISHLIST_ENTRY;

import java.time.LocalDate;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import net.dmcollection.server.card.RarityCode;
import net.dmcollection.server.card.internal.query.NameNormalizer;
import net.dmcollection.server.carddata.CardDataJson.RarityJson;
import org.jooq.Condition;
import org.jooq.DSLContext;
import org.jooq.Field;
import org.jooq.JSONB;
import org.jooq.Record;
import org.jooq.Table;
import org.jooq.TableField;
import org.jooq.impl.DSL;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

@Repository
public class CardDataRepository {

  private static final Logger log = LoggerFactory.getLogger(CardDataRepository.class);

  private static final Map<String, String> RARITY_DESCRIPTIONS =
      Map.of(RarityCode.NONE.name(), "レアリティなし");

  private final DSLContext db;

  public CardDataRepository(DSLContext db) {
    this.db = db;
  }

  public void processSetAliases(List<CardDataJson.SetAliasJson> aliases) {
    if (aliases == null || aliases.isEmpty()) return;
    for (var alias : aliases) {
      Integer oldSetId =
          db.select(CARD_SET.ID)
              .from(CARD_SET)
              .where(CARD_SET.CODE.eq(alias.oldCode()))
              .fetchOne(CARD_SET.ID);
      if (oldSetId == null) continue;

      Integer survivorSetId =
          db.select(CARD_SET.ID)
              .from(CARD_SET)
              .where(CARD_SET.CODE.eq(alias.newCode()))
              .fetchOne(CARD_SET.ID);

      if (survivorSetId == null) {
        db.update(CARD_SET)
            .set(CARD_SET.CODE, alias.newCode())
            .where(CARD_SET.ID.eq(oldSetId))
            .execute();
        log.info("Renamed set '{}' to '{}'", alias.oldCode(), alias.newCode());
      } else {
        db.update(PRINTING)
            .set(PRINTING.SET_ID, survivorSetId)
            .where(PRINTING.SET_ID.eq(oldSetId))
            .execute();
        db.deleteFrom(CARD_SET).where(CARD_SET.ID.eq(oldSetId)).execute();
        log.info(
            "Merged set '{}' (id={}) into '{}' (id={})",
            alias.oldCode(),
            oldSetId,
            alias.newCode(),
            survivorSetId);
      }
    }
  }

  public void processAliases(List<CardDataJson.CardAliasJson> aliases) {
    if (aliases == null || aliases.isEmpty()) return;
    for (var alias : aliases) {
      Integer oldCardId =
          db.select(CARD.ID).from(CARD).where(CARD.NAME.eq(alias.oldName())).fetchOne(CARD.ID);
      if (oldCardId == null) continue;

      Integer survivorCardId =
          db.select(CARD.ID).from(CARD).where(CARD.NAME.eq(alias.newName())).fetchOne(CARD.ID);

      if (survivorCardId == null) {
        // Simple rename
        db.update(CARD).set(CARD.NAME, alias.newName()).where(CARD.ID.eq(oldCardId)).execute();
        log.info("Renamed card '{}' to '{}'", alias.oldName(), alias.newName());
      } else {
        // Merge: re-point references from old card to survivor, then delete old card
        mergeCards(oldCardId, survivorCardId);
        log.info(
            "Merged card '{}' (id={}) into '{}' (id={})",
            alias.oldName(),
            oldCardId,
            alias.newName(),
            survivorCardId);
      }
    }
  }

  private void mergeCards(int oldCardId, int survivorCardId) {
    // Re-point printings (no unique constraint on card_id)
    db.update(PRINTING)
        .set(PRINTING.CARD_ID, survivorCardId)
        .where(PRINTING.CARD_ID.eq(oldCardId))
        .execute();

    // Re-point card_private_tag (PK: card_id, private_tag_id)
    // Delete old card's tags that would conflict with survivor's existing tags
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

    // Re-point deck_version_entry (UNIQUE: deck_version_id, card_id, printing_id)
    mergeQuantityEntries(
        oldCardId,
        survivorCardId,
        DECK_VERSION_ENTRY,
        DECK_VERSION_ENTRY.ID,
        DECK_VERSION_ENTRY.CARD_ID,
        DECK_VERSION_ENTRY.PRINTING_ID,
        DECK_VERSION_ENTRY.QUANTITY,
        DECK_VERSION_ENTRY.DECK_VERSION_ID);

    // Re-point wishlist_entry (UNIQUE NULLS NOT DISTINCT: wishlist_id, card_id, printing_id)
    mergeQuantityEntries(
        oldCardId,
        survivorCardId,
        WISHLIST_ENTRY,
        WISHLIST_ENTRY.ID,
        WISHLIST_ENTRY.CARD_ID,
        WISHLIST_ENTRY.PRINTING_ID,
        WISHLIST_ENTRY.QUANTITY,
        WISHLIST_ENTRY.WISHLIST_ID);

    // Re-point printing_side rows from old card's sides to survivor's sides (matched by
    // side_order).
    // Without this, the CASCADE delete of card_side would violate printing_side's FK.
    var survivorSidesByOrder =
        db.select(CARD_SIDE.ID, CARD_SIDE.SIDE_ORDER)
            .from(CARD_SIDE)
            .where(CARD_SIDE.CARD_ID.eq(survivorCardId))
            .fetchMap(CARD_SIDE.SIDE_ORDER, CARD_SIDE.ID);
    var oldSides =
        db.select(CARD_SIDE.ID, CARD_SIDE.SIDE_ORDER)
            .from(CARD_SIDE)
            .where(CARD_SIDE.CARD_ID.eq(oldCardId))
            .fetch();
    for (var oldSide : oldSides) {
      Integer survivorSideId = survivorSidesByOrder.get(oldSide.get(CARD_SIDE.SIDE_ORDER));
      if (survivorSideId != null) {
        db.update(PRINTING_SIDE)
            .set(PRINTING_SIDE.CARD_SIDE_ID, survivorSideId)
            .where(PRINTING_SIDE.CARD_SIDE_ID.eq(oldSide.get(CARD_SIDE.ID)))
            .execute();
      } else {
        db.deleteFrom(PRINTING_SIDE)
            .where(PRINTING_SIDE.CARD_SIDE_ID.eq(oldSide.get(CARD_SIDE.ID)))
            .execute();
      }
    }

    // Delete old card (CASCADE handles card_side, card_civ_group, card_keyword_ability,
    // card_public_tag, and any remaining card_private_tag)
    db.deleteFrom(CARD).where(CARD.ID.eq(oldCardId)).execute();
  }

  /**
   * Merges quantity-bearing entries from old card into survivor, handling unique constraint
   * conflicts by summing quantities.
   */
  private <R extends org.jooq.Record, P> void mergeQuantityEntries(
      int oldCardId,
      int survivorCardId,
      Table<R> table,
      TableField<R, Integer> idField,
      TableField<R, Integer> cardIdField,
      TableField<R, Integer> printingIdField,
      TableField<R, Integer> quantityField,
      TableField<R, P> parentIdField) {
    // Find conflicting old-card entries (same parent + printing already exists for survivor)
    var oldEntries =
        db.select(idField, parentIdField, printingIdField, quantityField)
            .from(table)
            .where(cardIdField.eq(oldCardId))
            .fetch();

    for (var row : oldEntries) {
      P parentId = row.get(parentIdField);
      int existingCount =
          db.fetchCount(
              table,
              cardIdField
                  .eq(survivorCardId)
                  .and(parentIdField.eq(parentId))
                  .and(printingIdField.isNotDistinctFrom(row.get(printingIdField))));

      if (existingCount > 0) {
        // Conflict: add quantity to survivor's entry and delete old entry
        db.update(table)
            .set(quantityField, quantityField.plus(row.get(quantityField)))
            .where(cardIdField.eq(survivorCardId))
            .and(parentIdField.eq(parentId))
            .and(printingIdField.isNotDistinctFrom(row.get(printingIdField)))
            .execute();
        db.deleteFrom(table).where(idField.eq(row.get(idField))).execute();
      }
    }

    // Re-point remaining non-conflicting entries
    db.update(table).set(cardIdField, survivorCardId).where(cardIdField.eq(oldCardId)).execute();
  }

  /**
   * Upsert a lookup entity identified by their value.
   *
   * @param entities The entities identified by their values
   * @param table The table to upsert into
   * @param valueColumn The column for the value
   * @param idColumn The column for the ID
   * @return A map of values to IDs, reflecting the table state after the upsert
   * @param <K> The ID column type
   * @param <T> The table type
   * @param <V> The value type
   */
  public <V, K, T extends Record> Map<V, K> upsertLookupEntity(
      Set<V> entities, Table<T> table, TableField<T, V> valueColumn, TableField<T, K> idColumn) {
    if (entities.isEmpty()) {
      return Collections.emptyMap();
    }
    Set<V> existingEntries = db.selectFrom(table).fetchSet(valueColumn);
    Set<V> toInsert = new HashSet<>(entities);
    toInsert.removeAll(existingEntries);

    if (!toInsert.isEmpty()) {
      var batch = db.batch(db.insertInto(table, valueColumn).values((V) null));
      for (var newEntry : toInsert) {
        batch = batch.bind(newEntry);
      }
      batch.execute();
    }
    return db.select(idColumn, valueColumn)
        .from(table)
        .where(valueColumn.in(entities))
        .fetchMap(valueColumn, idColumn);
  }

  /**
   * Upsert the rarities, plus the {@link RarityCode#NONE} rarity. New rarities are inserted with a
   * description; existing ones only get their sort order updated, and only if it changed, so
   * repeated imports of unchanged data never advance the identity sequence.
   *
   * @param rarities The rarities from the card data, may be null. For duplicate names, the last one
   *     wins.
   * @return A map of rarity names to IDs, reflecting the table state after the upsert
   */
  public Map<String, Short> upsertRarities(List<RarityJson> rarities) {
    Map<String, Short> sortOrders = new LinkedHashMap<>();
    sortOrders.put(RarityCode.NONE.name(), (short) 0);
    if (rarities != null) {
      rarities.forEach(r -> sortOrders.put(r.name(), r.sortOrder()));
    }

    Map<String, Short> existingSortOrders =
        db.select(RARITY.NAME, RARITY.SORT_ORDER)
            .from(RARITY)
            .fetchMap(RARITY.NAME, RARITY.SORT_ORDER);

    var inserts =
        db.batch(
            db.insertInto(RARITY, RARITY.NAME, RARITY.SORT_ORDER, RARITY.DESCRIPTION)
                .values((String) null, null, null));
    var updates =
        db.batch(
            db.update(RARITY)
                .set(RARITY.SORT_ORDER, (Short) null)
                .where(RARITY.NAME.eq((String) null)));
    for (var entry : sortOrders.entrySet()) {
      String name = entry.getKey();
      Short sortOrder = entry.getValue();
      if (!existingSortOrders.containsKey(name)) {
        inserts = inserts.bind(name, sortOrder, RARITY_DESCRIPTIONS.getOrDefault(name, name));
      } else if (!sortOrder.equals(existingSortOrders.get(name))) {
        updates = updates.bind(sortOrder, name);
      }
    }
    if (inserts.size() > 0) inserts.execute();
    if (updates.size() > 0) updates.execute();

    return db.select(RARITY.ID, RARITY.NAME)
        .from(RARITY)
        .where(RARITY.NAME.in(sortOrders.keySet()))
        .fetchMap(RARITY.NAME, RARITY.ID);
  }

  Map<String, Integer> upsertSetGroups(List<CardDataJson.SetGroupJson> setGroups) {
    if (setGroups != null) {
      insertOrUpdate(
          SET_GROUP,
          List.of(SET_GROUP.NAME),
          List.of(SET_GROUP.SORT_ORDER),
          setGroups,
          sg -> Arrays.asList(sg.name(), sg.sortOrder()));
    }

    return db.select(SET_GROUP.ID, SET_GROUP.NAME)
        .from(SET_GROUP)
        .fetchMap(SET_GROUP.NAME, SET_GROUP.ID);
  }

  public Map<String, Integer> upsertCardSets(
      List<CardDataJson.CardSetJson> cardSets,
      Map<String, Integer> setGroupIds,
      Map<String, Short> productTypeIds) {
    insertOrUpdate(
        CARD_SET,
        List.of(CARD_SET.CODE),
        List.of(
            CARD_SET.NAME, CARD_SET.RELEASE_DATE, CARD_SET.PRODUCT_TYPE_ID, CARD_SET.SET_GROUP_ID),
        cardSets,
        cs ->
            Arrays.asList(
                cs.code(),
                cs.name(),
                LocalDate.parse(cs.releaseDate()),
                productTypeIds.get(cs.productType()),
                setGroupIds.get(cs.setGroup())));
    return db.select(CARD_SET.ID, CARD_SET.CODE)
        .from(CARD_SET)
        .fetchMap(CARD_SET.CODE, CARD_SET.ID);
  }

  public Map<String, Integer> upsertCards(List<CardDataJson.CardJson> cards) {
    insertOrUpdate(
        CARD,
        List.of(CARD.NAME),
        List.of(
            CARD.IS_TWINPACT,
            CARD.DECK_ZONE,
            CARD.SORT_COST,
            CARD.SORT_POWER,
            CARD.SORT_POWER_MODIFIER,
            CARD.SORT_CIVILIZATION,
            CARD.SEARCH_NAME,
            CARD.SEARCH_READING),
        cards,
        card -> {
          List<NameNormalizer.SideName> sideNames =
              card.sides().stream()
                  .sorted(Comparator.comparingInt(CardDataJson.CardSideJson::sideOrder))
                  .map(side -> new NameNormalizer.SideName(side.name(), side.nameReading()))
                  .toList();
          return Arrays.asList(
              card.name(),
              card.isTwinpact(),
              card.deckZone(),
              card.sortCost(),
              card.sortPower(),
              card.sortPowerModifier(),
              toShortArray(card.sortCivilization()),
              NameNormalizer.normalize(card.name()),
              NameNormalizer.reading(sideNames));
        });
    return db.select(CARD.ID, CARD.NAME).from(CARD).fetchMap(CARD.NAME, CARD.ID);
  }

  public Map<Long, Integer> upsertCardSides(
      List<CardDataJson.CardJson> cards, JsonMapper jsonMapper, Map<String, Integer> cardIds) {
    List<List<Object>> rows = new ArrayList<>();
    for (var card : cards) {
      int cardId = cardIds.get(card.name());
      for (var side : card.sides()) {
        rows.add(
            Arrays.asList(
                cardId,
                (short) side.sideOrder(),
                side.name(),
                side.cost(),
                side.costIsInfinity(),
                side.power(),
                side.powerIsInfinity(),
                side.powerModifier(),
                toShortArray(side.civilizationIds()),
                side.nameReading(),
                side.nameRuby() == null
                    ? null
                    : JSONB.valueOf(jsonMapper.writeValueAsString(side.nameRuby()))));
      }
    }
    insertOrUpdate(
        CARD_SIDE,
        List.of(CARD_SIDE.CARD_ID, CARD_SIDE.SIDE_ORDER),
        List.of(
            CARD_SIDE.NAME,
            CARD_SIDE.COST,
            CARD_SIDE.COST_IS_INFINITY,
            CARD_SIDE.POWER,
            CARD_SIDE.POWER_IS_INFINITY,
            CARD_SIDE.POWER_MODIFIER,
            CARD_SIDE.CIVILIZATION_IDS,
            CARD_SIDE.NAME_READING,
            CARD_SIDE.NAME_RUBY),
        rows,
        row -> row);
    // Fetch all card side IDs
    Map<Long, Integer> result = new HashMap<>();
    db.select(CARD_SIDE.ID, CARD_SIDE.CARD_ID, CARD_SIDE.SIDE_ORDER)
        .from(CARD_SIDE)
        .fetch()
        .forEach(r ->
            result.put(
                cardSideKey(r.get(CARD_SIDE.CARD_ID), r.get(CARD_SIDE.SIDE_ORDER)),
                r.get(CARD_SIDE.ID)));
    return result;
  }

  public void replaceSideJunctions(
      List<CardDataJson.CardJson> cards,
      Map<String, Integer> cardIds,
      Map<Long, Integer> cardSideIds,
      Map<String, Short> cardTypeIds,
      Map<String, Short> raceIds) {
    if (cards.isEmpty()) return;
    // Collect all card side IDs to delete, then batch insert
    var allCardSideIdsList = new ArrayList<Integer>();
    for (var card : cards) {
      int cardId = cardIds.get(card.name());
      for (var side : card.sides()) {
        allCardSideIdsList.add(cardSideIds.get(cardSideKey(cardId, side.sideOrder())));
      }
    }

    // Batch delete card_side_card_type and card_side_race
    db.deleteFrom(CARD_SIDE_CARD_TYPE)
        .where(CARD_SIDE_CARD_TYPE.CARD_SIDE_ID.in(allCardSideIdsList))
        .execute();
    db.deleteFrom(CARD_SIDE_RACE)
        .where(CARD_SIDE_RACE.CARD_SIDE_ID.in(allCardSideIdsList))
        .execute();

    // Batch insert card_side_card_type
    var ctBatch =
        db.batch(
            db.insertInto(CARD_SIDE_CARD_TYPE)
                .columns(
                    CARD_SIDE_CARD_TYPE.CARD_SIDE_ID,
                    CARD_SIDE_CARD_TYPE.CARD_TYPE_ID,
                    CARD_SIDE_CARD_TYPE.POSITION)
                .values(DSL.val((Integer) null), DSL.val((Short) null), DSL.val((Short) null)));
    // Batch insert card_side_race
    var raceBatch =
        db.batch(
            db.insertInto(CARD_SIDE_RACE)
                .columns(
                    CARD_SIDE_RACE.CARD_SIDE_ID, CARD_SIDE_RACE.RACE_ID, CARD_SIDE_RACE.POSITION)
                .values(DSL.val((Integer) null), DSL.val((Short) null), DSL.val((Short) null)));

    boolean hasCardTypes = false;
    boolean hasRaces = false;
    for (var card : cards) {
      int cardId = cardIds.get(card.name());
      for (var side : card.sides()) {
        int cardSideId = cardSideIds.get(cardSideKey(cardId, side.sideOrder()));
        for (int i = 0; i < side.cardTypes().size(); i++) {
          ctBatch = ctBatch.bind(cardSideId, cardTypeIds.get(side.cardTypes().get(i)), (short) i);
          hasCardTypes = true;
        }
        for (int i = 0; i < side.races().size(); i++) {
          raceBatch = raceBatch.bind(cardSideId, raceIds.get(side.races().get(i)), (short) i);
          hasRaces = true;
        }
      }
    }
    if (hasCardTypes) ctBatch.execute();
    if (hasRaces) raceBatch.execute();
  }

  private record CivGroupKey(int cardId, List<Short> civilizationIds, boolean includesColorless) {}

  /**
   * Brings card_civ_group in line with the data, keeping rows that are unchanged so their IDs are
   * not re-drawn. A card can have several identical groups, so rows are matched as a multiset.
   */
  public void syncCivGroups(
      List<CardDataJson.CivGroupJson> civGroups, Map<String, Integer> cardIds) {
    if (civGroups == null || civGroups.isEmpty()) return;

    // cardIds covers every card, so this is every existing civ group
    Map<CivGroupKey, Deque<Integer>> existingIds = new HashMap<>();
    db.select(
            CARD_CIV_GROUP.ID,
            CARD_CIV_GROUP.CARD_ID,
            CARD_CIV_GROUP.CIVILIZATION_IDS,
            CARD_CIV_GROUP.INCLUDES_COLORLESS_SIDE)
        .from(CARD_CIV_GROUP)
        .fetch()
        .forEach(r ->
            existingIds
                .computeIfAbsent(
                    new CivGroupKey(
                        r.get(CARD_CIV_GROUP.CARD_ID),
                        Arrays.asList(r.get(CARD_CIV_GROUP.CIVILIZATION_IDS)),
                        r.get(CARD_CIV_GROUP.INCLUDES_COLORLESS_SIDE)),
                    k -> new ArrayDeque<>())
                .add(r.get(CARD_CIV_GROUP.ID)));

    List<CivGroupKey> toInsert = new ArrayList<>();
    for (var group : civGroups) {
      Integer cardId = cardIds.get(group.cardName());
      if (cardId == null) continue;
      List<Integer> rawIds = group.civilizationIds();
      // Strip "0" civilization, in our schema colorless is the absence of any civilizations
      List<Integer> colorCivIds =
          rawIds == null ? List.of() : rawIds.stream().filter(id -> id != 0).toList();
      var key =
          new CivGroupKey(
              cardId, Arrays.asList(toShortArray(colorCivIds)), group.includesColorlessSide());
      Deque<Integer> matching = existingIds.get(key);
      if (matching != null && !matching.isEmpty()) {
        matching.poll(); // unchanged row, keep it
      } else {
        toInsert.add(key);
      }
    }

    Integer[] staleIds =
        existingIds.values().stream().flatMap(Deque::stream).toArray(Integer[]::new);
    if (staleIds.length > 0) {
      db.deleteFrom(CARD_CIV_GROUP).where(CARD_CIV_GROUP.ID.eq(DSL.any(staleIds))).execute();
    }
    if (toInsert.isEmpty()) return;

    var batch =
        db.batch(
            db.insertInto(CARD_CIV_GROUP)
                .columns(
                    CARD_CIV_GROUP.CARD_ID,
                    CARD_CIV_GROUP.CIVILIZATION_IDS,
                    CARD_CIV_GROUP.INCLUDES_COLORLESS_SIDE)
                .values(DSL.val((Integer) null), DSL.val((Short[]) null), DSL.val((Boolean) null)));
    for (var key : toInsert) {
      batch =
          batch.bind(
              key.cardId(), key.civilizationIds().toArray(Short[]::new), key.includesColorless());
    }
    batch.execute();
  }

  public Map<String, Integer> upsertAbilities(List<CardDataJson.PrintingJson> printings) {
    // Collect all unique ability (text, search_text) pairs
    Map<String, String> abilityTexts = new LinkedHashMap<>();
    for (var printing : printings) {
      for (var side : printing.sides()) {
        if (side.abilities() != null) {
          for (var ability : side.abilities()) {
            abilityTexts.putIfAbsent(ability.text(), ability.searchText());
          }
        }
      }
    }

    if (abilityTexts.isEmpty()) return Map.of();

    insertOrUpdate(
        ABILITY,
        List.of(ABILITY.TEXT),
        List.of(ABILITY.SEARCH_TEXT),
        abilityTexts.entrySet(),
        entry -> Arrays.asList(entry.getKey(), entry.getValue()));

    // Fetch all ability IDs
    return db.select(ABILITY.ID, ABILITY.TEXT)
        .from(ABILITY)
        .where(ABILITY.TEXT.in(abilityTexts.keySet()))
        .fetchMap(ABILITY.TEXT, ABILITY.ID);
  }

  public Map<String, Integer> upsertPrintings(
      List<CardDataJson.PrintingJson> printings,
      Map<String, Integer> cardIds,
      Map<String, Integer> setIds,
      Map<String, Short> rarityIds,
      Map<String, Integer> illustratorIds) {
    insertOrUpdate(
        PRINTING,
        List.of(PRINTING.OFFICIAL_SITE_ID),
        List.of(
            PRINTING.CARD_ID,
            PRINTING.SET_ID,
            PRINTING.COLLECTOR_NUMBER,
            PRINTING.RARITY_ID,
            PRINTING.ILLUSTRATOR_ID),
        printings,
        p -> {
          Short rarityId =
              (p.rarity() != null && !p.rarity().isEmpty()) ? rarityIds.get(p.rarity()) : null;
          Integer illustratorId =
              (p.illustrator() != null && !p.illustrator().isEmpty())
                  ? illustratorIds.get(p.illustrator())
                  : null;
          return Arrays.asList(
              p.officialSiteId(),
              cardIds.get(p.cardName()),
              setIds.get(p.setCode()),
              p.collectorNumber(),
              rarityId,
              illustratorId);
        });
    return db.select(PRINTING.ID, PRINTING.OFFICIAL_SITE_ID)
        .from(PRINTING)
        .fetchMap(PRINTING.OFFICIAL_SITE_ID, PRINTING.ID);
  }

  public void syncPrintingSides(
      List<CardDataJson.PrintingJson> printings,
      Map<String, Integer> printingIds,
      Map<String, Integer> cardIds,
      Map<Long, Integer> cardSideIds,
      Map<String, Integer> abilityIds) {
    if (printings.isEmpty()) return;

    List<List<Object>> rows = new ArrayList<>();
    Set<Long> wantedKeys = new HashSet<>();
    for (var p : printings) {
      int printingId = printingIds.get(p.officialSiteId());
      int cardId = cardIds.get(p.cardName());
      for (var side : p.sides()) {
        int cardSideId = cardSideIds.get(cardSideKey(cardId, side.sideOrder()));
        rows.add(Arrays.asList(printingId, cardSideId, side.flavorText(), side.imageFilename()));
        wantedKeys.add(printingSideKey(printingId, cardSideId));
      }
    }

    // Delete printing sides that are no longer in the data (cascades to printing_side_ability).
    // printingIds covers every printing, so the existing rows are the whole table.
    Integer[] staleIds =
        db
            .select(PRINTING_SIDE.ID, PRINTING_SIDE.PRINTING_ID, PRINTING_SIDE.CARD_SIDE_ID)
            .from(PRINTING_SIDE)
            .fetch()
            .stream()
            .filter(r ->
                !wantedKeys.contains(
                    printingSideKey(
                        r.get(PRINTING_SIDE.PRINTING_ID), r.get(PRINTING_SIDE.CARD_SIDE_ID))))
            .map(r -> r.get(PRINTING_SIDE.ID))
            .toArray(Integer[]::new);
    if (staleIds.length > 0) {
      db.deleteFrom(PRINTING_SIDE).where(PRINTING_SIDE.ID.eq(DSL.any(staleIds))).execute();
    }

    insertOrUpdate(
        PRINTING_SIDE,
        List.of(PRINTING_SIDE.PRINTING_ID, PRINTING_SIDE.CARD_SIDE_ID),
        List.of(PRINTING_SIDE.FLAVOR_TEXT, PRINTING_SIDE.IMAGE_FILENAME),
        rows,
        row -> row);

    // printing_side_ability has no identity column, so it is simply rebuilt from the data.
    // Every printing side is covered by the data at this point, so this clears the whole table.
    db.deleteFrom(PRINTING_SIDE_ABILITY).execute();

    // Fetch all printing_side IDs keyed by (printing_id, card_side_id)
    Map<Long, Integer> printingSideIds = new HashMap<>();
    db.select(PRINTING_SIDE.ID, PRINTING_SIDE.PRINTING_ID, PRINTING_SIDE.CARD_SIDE_ID)
        .from(PRINTING_SIDE)
        .fetch()
        .forEach(r ->
            printingSideIds.put(
                printingSideKey(
                    r.get(PRINTING_SIDE.PRINTING_ID), r.get(PRINTING_SIDE.CARD_SIDE_ID)),
                r.get(PRINTING_SIDE.ID)));

    // Batch insert all printing_side_ability
    var psaBatch =
        db.batch(
            db.insertInto(PRINTING_SIDE_ABILITY)
                .columns(
                    PRINTING_SIDE_ABILITY.PRINTING_SIDE_ID,
                    PRINTING_SIDE_ABILITY.ABILITY_ID,
                    PRINTING_SIDE_ABILITY.POSITION,
                    PRINTING_SIDE_ABILITY.INDENT_LEVEL)
                .values(
                    DSL.val((Integer) null),
                    DSL.val((Integer) null),
                    DSL.val((Short) null),
                    DSL.val((Short) null)));
    boolean hasAbilities = false;
    for (var p : printings) {
      int printingId = printingIds.get(p.officialSiteId());
      int cardId = cardIds.get(p.cardName());
      for (var side : p.sides()) {
        if (side.abilities() == null) continue;
        int cardSideId = cardSideIds.get(cardSideKey(cardId, side.sideOrder()));
        int printingSideId = printingSideIds.get(printingSideKey(printingId, cardSideId));
        for (var ability : side.abilities()) {
          Integer abilityId = abilityIds.get(ability.text());
          psaBatch.bind(
              printingSideId, abilityId, (short) ability.position(), (short) ability.indentLevel());
          hasAbilities = true;
        }
      }
    }
    if (hasAbilities) psaBatch.execute();
  }

  /**
   * Inserts the items whose key does not exist in {@code table} yet and updates existing rows whose
   * {@code updateFields} differ from the item. Unlike {@code INSERT ... ON CONFLICT}, which draws a
   * value from the identity sequence for every row it attempts, this only draws for rows that are
   * actually inserted, so repeated imports of unchanged data never advance a sequence.
   *
   * <p>{@code rowOf} must return the values for {@code keyFields}, then {@code updateFields}, in
   * that order and with the Java types of the fields (key values are compared against keys fetched
   * from the database). For duplicate keys, the last item wins.
   */
  public <R extends Record, T> void insertOrUpdate(
      Table<R> table,
      List<? extends TableField<R, ?>> keyFields,
      List<? extends TableField<R, ?>> updateFields,
      Collection<T> items,
      Function<T, List<Object>> rowOf) {
    if (items.isEmpty()) return;
    int keyCount = keyFields.size();
    int updateCount = updateFields.size();

    Set<List<Object>> existingKeys = new HashSet<>();
    db.select(keyFields).from(table).fetch().forEach(r -> existingKeys.add(r.intoList()));

    Map<List<Object>, List<Object>> rowsByKey = new LinkedHashMap<>();
    for (T item : items) {
      List<Object> row = rowOf.apply(item);
      rowsByKey.put(new ArrayList<>(row.subList(0, keyCount)), row);
    }

    List<Object[]> inserts = new ArrayList<>();
    List<Object[]> updates = new ArrayList<>();
    for (var entry : rowsByKey.entrySet()) {
      List<Object> row = entry.getValue();
      if (!existingKeys.contains(entry.getKey())) {
        inserts.add(row.toArray());
      } else if (updateCount > 0) {
        // Bind order: SET values, key values, then the SET values again for the change guard
        List<Object> values = row.subList(keyCount, row.size());
        List<Object> binds = new ArrayList<>(values);
        binds.addAll(entry.getKey());
        binds.addAll(values);
        updates.add(binds.toArray());
      }
    }

    if (!updates.isEmpty()) {
      Map<Field<?>, Field<?>> assignments = new LinkedHashMap<>();
      updateFields.forEach(f -> assignments.put(f, param(f)));
      var newValues = updateFields.stream().map(CardDataRepository::param).toList();
      var update =
          db.update(table)
              .set(assignments)
              .where(keyFields.stream().map(CardDataRepository::eqParam).toList())
              .and(DSL.row(updateFields).isDistinctFrom(DSL.row(newValues)));
      var batch = db.batch(update);
      for (var row : updates) {
        batch = batch.bind(row);
      }
      batch.execute();
    }

    if (!inserts.isEmpty()) {
      List<TableField<R, ?>> columns = new ArrayList<>(keyFields);
      columns.addAll(updateFields);
      var insert =
          db.insertInto(table)
              .columns(columns)
              .values(columns.stream().map(CardDataRepository::param).toList());
      var batch = db.batch(insert);
      for (var row : inserts) {
        batch = batch.bind(row);
      }
      batch.execute();
    }
  }

  private static long printingSideKey(int printingId, int cardSideId) {
    return ((long) printingId << 32) | (cardSideId & 0xFFFFFFFFL);
  }

  private static long cardSideKey(int cardId, int sideOrder) {
    return ((long) cardId << 32) | (sideOrder & 0xFFFFFFFFL);
  }

  private static Field<?> param(Field<?> field) {
    return DSL.val(null, field);
  }

  private static <V> Condition eqParam(Field<V> field) {
    return field.eq(DSL.val(null, field));
  }

  private static Short[] toShortArray(List<Integer> ints) {
    if (ints == null || ints.isEmpty()) return new Short[0];
    return ints.stream().map(Integer::shortValue).toArray(Short[]::new);
  }
}
