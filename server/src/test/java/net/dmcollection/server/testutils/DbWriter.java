package net.dmcollection.server.testutils;

import static net.dmcollection.server.jooq.generated.card_data.Tables.ABILITY;
import static net.dmcollection.server.jooq.generated.card_data.Tables.CARD;
import static net.dmcollection.server.jooq.generated.card_data.Tables.CARD_CIV_GROUP;
import static net.dmcollection.server.jooq.generated.card_data.Tables.CARD_SET;
import static net.dmcollection.server.jooq.generated.card_data.Tables.CARD_SIDE;
import static net.dmcollection.server.jooq.generated.card_data.Tables.CARD_SIDE_CARD_TYPE;
import static net.dmcollection.server.jooq.generated.card_data.Tables.CARD_SIDE_RACE;
import static net.dmcollection.server.jooq.generated.card_data.Tables.CARD_TYPE;
import static net.dmcollection.server.jooq.generated.card_data.Tables.PRINTING;
import static net.dmcollection.server.jooq.generated.card_data.Tables.PRINTING_SIDE;
import static net.dmcollection.server.jooq.generated.card_data.Tables.PRINTING_SIDE_ABILITY;
import static net.dmcollection.server.jooq.generated.card_data.Tables.PRODUCT_TYPE;
import static net.dmcollection.server.jooq.generated.card_data.Tables.RACE;
import static net.dmcollection.server.jooq.generated.card_data.Tables.RARITY;
import static net.dmcollection.server.jooq.generated.card_data.Tables.SET_GROUP;
import static net.dmcollection.server.jooq.generated.public_.Tables.CARD_SEARCH;
import static net.dmcollection.server.jooq.generated.public_.Tables.COLLECTION_ENTRY;
import static org.jooq.impl.DSL.coalesce;
import static org.jooq.impl.DSL.max;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import net.dmcollection.server.card.Civilization;
import net.dmcollection.server.card.RarityCode;
import net.dmcollection.server.card.internal.query.CardTypeResolver;
import net.dmcollection.server.card.internal.query.NameNormalizer;
import net.dmcollection.server.card.internal.query.NameNormalizer.SideName;
import net.dmcollection.server.jooq.generated.card_data.tables.records.AbilityRecord;
import net.dmcollection.server.jooq.generated.card_data.tables.records.CardCivGroupRecord;
import net.dmcollection.server.jooq.generated.card_data.tables.records.CardRecord;
import net.dmcollection.server.jooq.generated.card_data.tables.records.CardSetRecord;
import net.dmcollection.server.jooq.generated.card_data.tables.records.CardSideCardTypeRecord;
import net.dmcollection.server.jooq.generated.card_data.tables.records.CardSideRaceRecord;
import net.dmcollection.server.jooq.generated.card_data.tables.records.CardSideRecord;
import net.dmcollection.server.jooq.generated.card_data.tables.records.CardTypeRecord;
import net.dmcollection.server.jooq.generated.card_data.tables.records.PrintingRecord;
import net.dmcollection.server.jooq.generated.card_data.tables.records.PrintingSideAbilityRecord;
import net.dmcollection.server.jooq.generated.card_data.tables.records.PrintingSideRecord;
import net.dmcollection.server.jooq.generated.card_data.tables.records.ProductTypeRecord;
import net.dmcollection.server.jooq.generated.card_data.tables.records.RaceRecord;
import net.dmcollection.server.jooq.generated.card_data.tables.records.RarityRecord;
import net.dmcollection.server.jooq.generated.card_data.tables.records.SetGroupRecord;
import net.dmcollection.server.jooq.generated.public_.tables.records.CollectionEntryRecord;
import org.jooq.Condition;
import org.jooq.DSLContext;
import org.jooq.JSONB;
import org.jooq.Table;
import org.jooq.TableField;
import org.jooq.TableRecord;
import org.jspecify.annotations.NonNull;

public class DbWriter {

  private final DSLContext db;

  public DbWriter(DSLContext db) {
    this.db = db;
  }

  /**
   * Returns the id of the row matching {@code key} after updating it from {@code record}, or
   * inserts {@code record} under a new id.
   */
  private <R extends TableRecord<R>> int upsert(
      Table<R> table, TableField<R, Integer> idField, Condition key, R entity) {
    Integer existing = db.select(idField).from(table).where(key).fetchOne(idField);
    if (existing != null) {
      db.update(table).set(entity).where(idField.eq(existing)).execute();
      return existing;
    }
    int id = nextId(table, idField);
    entity.set(idField, id);
    db.insertInto(table).set(entity).execute();
    return id;
  }

  /** The next free id of a card_data table; tests run sequentially. */
  private int nextId(Table<?> table, TableField<?, Integer> idField) {
    Integer id =
        db.select(coalesce(max(idField), 0).plus(1)).from(table).fetchOne(0, Integer.class);
    return id == null ? 1 : id;
  }

  public int upsertSetGroup(String name, int sortOrder) {
    var table = SET_GROUP;
    Integer existing =
        db.select(table.ID)
            .from(table)
            .where(table.NAME.eq(name).and(table.SORT_ORDER.eq(sortOrder)))
            .fetchOne(table.ID);
    if (existing == null) {
      int id = nextId(table, table.ID);
      db.insertInto(table)
          .set(new SetGroupRecord().setId(id).setName(name).setSortOrder(sortOrder))
          .execute();
      return id;
    }
    return existing;
  }

  public int getSetId(String setCode) {
    Integer id =
        db.select(CARD_SET.ID)
            .from(CARD_SET)
            .where(CARD_SET.CODE.eq(setCode))
            .fetchOne(CARD_SET.ID);
    if (id == null) {
      throw new IllegalArgumentException("No set with code " + setCode);
    }
    return id;
  }

  public int upsertSet(
      String setCode, String name, LocalDate release, String productType, Integer groupId) {
    var table = CARD_SET;
    int typeId = upsertProductType(productType);
    var cardSet =
        new CardSetRecord()
            .setCode(setCode)
            .setName(name)
            .setReleaseDate(release)
            .setProductTypeId(typeId)
            .setSetGroupId(groupId);
    return upsert(table, table.ID, table.CODE.eq(setCode), cardSet);
  }

  public int upsertRace(String race) {
    return upsert(RACE, RACE.ID, RACE.NAME.eq(race), new RaceRecord().setName(race));
  }

  private int upsertCardType(String cardType) {
    return upsert(
        CARD_TYPE,
        CARD_TYPE.ID,
        CARD_TYPE.NAME.eq(cardType),
        new CardTypeRecord().setName(cardType));
  }

  private void addTypeToSide(String cardType, int cardSideId, int position) {
    int typeId = upsertCardType(cardType);
    var table = CARD_SIDE_CARD_TYPE;
    db.deleteFrom(table)
        .where(table.CARD_SIDE_ID.eq(cardSideId), table.POSITION.eq(position))
        .execute();
    var rel = new CardSideCardTypeRecord();
    rel.setCardSideId(cardSideId).setCardTypeId(typeId).setPosition(position);
    db.insertInto(table).set(rel).execute();
  }

  private void addRaceToSide(String race, int cardSideId, int position) {
    int raceId = upsertRace(race);
    var rel = new CardSideRaceRecord();
    rel.setCardSideId(cardSideId).setRaceId(raceId).setPosition(position);
    // conflict target is the (non-deferrable) primary key
    db.insertInto(CARD_SIDE_RACE)
        .set(rel)
        .onConflict(CARD_SIDE_RACE.RACE_ID, CARD_SIDE_RACE.CARD_SIDE_ID)
        .doNothing()
        .execute();
  }

  public void addAbility(int printingSideId, String text, int position, int indent) {
    var ability = new AbilityRecord().setText(text).setSearchText(text);
    int id = upsert(ABILITY, ABILITY.ID, ABILITY.TEXT.eq(text), ability);

    var table = PRINTING_SIDE_ABILITY;
    db.deleteFrom(table)
        .where(table.PRINTING_SIDE_ID.eq(printingSideId), table.POSITION.eq(position))
        .execute();
    var sideAbility =
        new PrintingSideAbilityRecord()
            .setPrintingSideId(printingSideId)
            .setAbilityId(id)
            .setPosition(position)
            .setIndentLevel(indent);
    db.insertInto(table).set(sideAbility).execute();
  }

  public int upsertProductType(String typeName) {
    var pt = PRODUCT_TYPE;
    return upsert(pt, pt.ID, pt.NAME.eq(typeName), new ProductTypeRecord().setName(typeName));
  }

  private int upsertRarity(RarityCode rarityCode) {
    if (rarityCode == RarityCode.NONE) {
      throw new IllegalArgumentException("NONE rarity should be null");
    }
    var r = RARITY;
    Integer existing = db.select(r.ID).from(r).where(r.NAME.eq(rarityCode.name())).fetchOne(r.ID);
    if (existing != null) return existing;
    int id = nextId(r, r.ID);
    db.insertInto(r)
        .set(
            new RarityRecord()
                .setId(id)
                .setName(rarityCode.toString())
                .setSortOrder(rarityCode.ordinal()))
        .execute();
    return id;
  }

  public void upsertCollectionEntry(UUID userId, int printingId, int quantity) {
    var table = COLLECTION_ENTRY;
    CollectionEntryRecord entry =
        new CollectionEntryRecord()
            .setUserId(userId)
            .setPrintingId(printingId)
            .setQuantity(quantity);
    db.insertInto(table)
        .set(entry)
        .onConflict(table.USER_ID, table.PRINTING_ID)
        .doUpdate()
        .set(entry)
        .execute();
  }

  public int upsertPrinting(int cardId, int setId, String dmId, String idText, RarityCode rarity) {
    var table = PRINTING;
    Integer rarityId = rarity == null || rarity == RarityCode.NONE ? null : upsertRarity(rarity);
    var printing =
        new PrintingRecord()
            .setCardId(cardId)
            .setSetId(setId)
            .setDmId(dmId)
            .setTakaratomyId(dmId)
            .setCollectorNumber(idText)
            .setRarityId(rarityId);
    return upsert(table, table.ID, table.DM_ID.eq(dmId), printing);
  }

  public int upsertPrintingSide(
      int printingId, int cardSideId, String flavorText, String imageFileName) {
    var table = PRINTING_SIDE;
    var side =
        new PrintingSideRecord()
            .setPrintingId(printingId)
            .setCardSideId(cardSideId)
            .setFlavorText(flavorText)
            .setImageFilename(imageFileName);
    return upsert(
        table,
        table.ID,
        table.PRINTING_ID.eq(printingId).and(table.CARD_SIDE_ID.eq(cardSideId)),
        side);
  }

  public int upsertCardSide(
      int cardId,
      int position,
      String name,
      String nameReading,
      String nameRubyJson,
      TestFixtureBuilder.Cost cost,
      TestFixtureBuilder.Power power,
      Collection<Civilization> civs,
      List<String> cardTypes,
      CardTypeResolver cardTypeResolver,
      List<String> races) {
    Integer[] civIds = civsWithoutZero(civs);
    var side = new CardSideRecord();
    if (cost == null) {
      cost = new TestFixtureBuilder.Cost();
    }
    if (power == null) {
      power = new TestFixtureBuilder.Power();
    }
    side.setCardId(cardId)
        .setSideOrder(position)
        .setName(name)
        .setNameReading(nameReading)
        .setNameRuby(nameRubyJson != null ? JSONB.valueOf(nameRubyJson) : null)
        .setCost(cost.value)
        .setCostIsInfinity(cost.isInfinite)
        .setPower(power.value)
        .setPowerIsInfinity(power.isInfinite)
        .setPowerModifier(power.modifier.value())
        .setCivilizationIds(civIds);

    var table = CARD_SIDE;
    int id =
        upsert(table, table.ID, table.CARD_ID.eq(cardId).and(table.SIDE_ORDER.eq(position)), side);

    if (cardTypes != null) {
      for (int i = 0; i < cardTypes.size(); i++) {
        addTypeToSide(cardTypes.get(i), id, i);
      }
      cardTypeResolver.loadNameToId();
    }

    if (races != null) {
      for (int i = 0; i < races.size(); i++) {
        addRaceToSide(races.get(i), id, i);
      }
    }

    return id;
  }

  public void updateSearchColumns(int cardId, String cardName, List<SideName> sides) {
    String searchName = NameNormalizer.normalize(cardName);
    String searchReading = NameNormalizer.reading(sides);
    db.insertInto(CARD_SEARCH)
        .set(CARD_SEARCH.CARD_ID, cardId)
        .set(CARD_SEARCH.SEARCH_NAME, searchName)
        .set(CARD_SEARCH.SEARCH_READING, searchReading)
        .onConflict(CARD_SEARCH.CARD_ID)
        .doUpdate()
        .set(CARD_SEARCH.SEARCH_NAME, searchName)
        .set(CARD_SEARCH.SEARCH_READING, searchReading)
        .execute();
  }

  private void upsertCivGroups(
      int cardId, boolean twinpact, Collection<? extends Collection<Civilization>> civs) {
    final var table = CARD_CIV_GROUP;
    // delete existing
    db.deleteFrom(table).where(table.CARD_ID.eq(cardId)).execute();
    if (twinpact) {
      // Twinpact: single row with union of all sides' civilizations
      boolean includesColorlessSide = containsZeroSide(civs);
      var civIds =
          civsWithoutZero(civs.stream().flatMap(Collection::stream).collect(Collectors.toSet()));
      var group =
          new CardCivGroupRecord()
              .setId(nextId(table, table.ID))
              .setCardId(cardId)
              .setCivilizationIds(civIds)
              .setIncludesColorlessSide(includesColorlessSide);
      db.insertInto(table).set(group).execute();
    } else {
      // one row per side
      for (var sideCivs : civs) {
        var civIds = civsWithoutZero(sideCivs);
        var group =
            new CardCivGroupRecord()
                .setId(nextId(table, table.ID))
                .setCardId(cardId)
                .setCivilizationIds(civIds)
                .setIncludesColorlessSide(civIds.length == 0);
        db.insertInto(table).set(group).execute();
      }
    }
  }

  public int upsertCard(
      @NonNull String name,
      boolean twinpact,
      Integer sortCost,
      Integer sortPower,
      int sortPowerModifier,
      Collection<? extends Collection<Civilization>> sideCivs,
      String zone) {
    var sortCivilization =
        civsWithoutZero(sideCivs.stream().flatMap(Collection::stream).collect(Collectors.toSet()));
    CardRecord cardRecord = new CardRecord();
    cardRecord
        .setName(name)
        .setIsTwinpact(twinpact)
        .setSortCost(sortCost)
        .setSortPower(sortPower)
        .setSortPowerModifier(sortPowerModifier)
        .setSortCivilization(sortCivilization)
        .setDeckZone(zone);
    int id = upsert(CARD, CARD.ID, CARD.NAME.eq(name), cardRecord);
    upsertCivGroups(id, twinpact, sideCivs);
    return id;
  }

  private boolean containsZeroSide(Collection<? extends Collection<Civilization>> civilizations) {
    boolean sideOnlyZero = false;
    for (var collection : civilizations) {
      sideOnlyZero =
          sideOnlyZero
              || collection.stream()
                  .filter(c -> c != Civilization.ZERO)
                  .collect(Collectors.toSet())
                  .isEmpty();
    }
    return sideOnlyZero;
  }

  private Integer[] civsWithoutZero(Collection<Civilization> civs) {
    return civs.stream()
        .filter(c -> c != Civilization.ZERO)
        .map(Civilization::ordinal)
        .distinct()
        .sorted()
        .toArray(Integer[]::new);
  }
}
