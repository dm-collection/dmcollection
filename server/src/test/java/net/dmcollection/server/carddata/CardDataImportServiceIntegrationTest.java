package net.dmcollection.server.carddata;

import static net.dmcollection.server.jooq.generated.Tables.ABILITY;
import static net.dmcollection.server.jooq.generated.Tables.APP_USER;
import static net.dmcollection.server.jooq.generated.Tables.CARD;
import static net.dmcollection.server.jooq.generated.Tables.CARD_CIV_GROUP;
import static net.dmcollection.server.jooq.generated.Tables.CARD_PRIVATE_TAG;
import static net.dmcollection.server.jooq.generated.Tables.CARD_SET;
import static net.dmcollection.server.jooq.generated.Tables.CARD_SIDE;
import static net.dmcollection.server.jooq.generated.Tables.CARD_SIDE_CARD_TYPE;
import static net.dmcollection.server.jooq.generated.Tables.DECK;
import static net.dmcollection.server.jooq.generated.Tables.DECK_VERSION;
import static net.dmcollection.server.jooq.generated.Tables.DECK_VERSION_ENTRY;
import static net.dmcollection.server.jooq.generated.Tables.PRINTING;
import static net.dmcollection.server.jooq.generated.Tables.PRINTING_SIDE;
import static net.dmcollection.server.jooq.generated.Tables.PRINTING_SIDE_ABILITY;
import static net.dmcollection.server.jooq.generated.Tables.PRIVATE_TAG;
import static net.dmcollection.server.jooq.generated.Tables.PRODUCT_TYPE;
import static net.dmcollection.server.jooq.generated.Tables.RACE;
import static net.dmcollection.server.jooq.generated.Tables.RARITY;
import static net.dmcollection.server.jooq.generated.Tables.SET_GROUP;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import net.dmcollection.server.IntegrationTestBase;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

@Transactional
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class CardDataImportServiceIntegrationTest extends IntegrationTestBase {

  @Autowired CardDataImportService importService;

  @Autowired JsonMapper objectMapper;

  private CardDataJson data;

  @BeforeAll
  void importData() throws Exception {
    try (InputStream is =
        getClass().getResourceAsStream("/net/dmcollection/card-data/json/card-data.json")) {
      data = objectMapper.readValue(is, CardDataJson.class);
    }
    importService.importCardData(data);
  }

  @AfterAll
  void deleteData() {
    dsl.truncateTable(SET_GROUP).cascade().execute();
    dsl.truncateTable(CARD).cascade().execute();
    dsl.truncateTable(ABILITY).cascade().execute();
  }

  @Test
  void countsMatchJsonInput() {
    assertThat(dsl.fetchCount(CARD)).isEqualTo(data.cards().size());
    assertThat(dsl.fetchCount(PRINTING)).isEqualTo(data.printings().size());
    assertThat(dsl.fetchCount(SET_GROUP)).isEqualTo(data.setGroups().size());
    assertThat(dsl.fetchCount(CARD_SET)).isEqualTo(data.cardSets().size());
  }

  @Test
  void singleSideCardImportedCorrectly() {
    var card = dsl.selectFrom(CARD).where(CARD.NAME.eq("天空の守護者グラン・ギューレ")).fetchOne();
    assertThat(card).isNotNull();
    assertThat(card.getIsTwinpact()).isFalse();
    assertThat(card.getSortCost()).isEqualTo(6);
    assertThat(card.getSortPower()).isEqualTo(9000);
    assertThat(card.getDeckZone()).isEqualTo("main");
    assertThat(card.getSortCivilization()).containsExactly((short) 1);

    var sides =
        dsl.selectFrom(CARD_SIDE)
            .where(CARD_SIDE.CARD_ID.eq(card.getId()))
            .orderBy(CARD_SIDE.SIDE_ORDER)
            .fetch();
    assertThat(sides).hasSize(1);
    assertThat(sides.getFirst().getName()).isEqualTo("天空の守護者グラン・ギューレ");
    assertThat(sides.getFirst().getCivilizationIds()).containsExactly((short) 1);

    // Verify card types
    var types =
        dsl.selectFrom(CARD_SIDE_CARD_TYPE)
            .where(CARD_SIDE_CARD_TYPE.CARD_SIDE_ID.eq(sides.getFirst().getId()))
            .fetch();
    assertThat(types).hasSize(1);

    // Verify civ group
    var civGroups =
        dsl.selectFrom(CARD_CIV_GROUP).where(CARD_CIV_GROUP.CARD_ID.eq(card.getId())).fetch();
    assertThat(civGroups).hasSize(1);
    assertThat(civGroups.getFirst().getCivilizationIds()).containsExactly((short) 1);
    assertThat(civGroups.getFirst().getIncludesColorlessSide()).isFalse();
  }

  @Test
  void readingsImported() {
    var card = dsl.selectFrom(CARD).where(CARD.NAME.eq("天空の守護者グラン・ギューレ")).fetchOne();
    assertThat(card).isNotNull();
    assertThat(card.getSearchName()).isEqualTo("天空ノ守護者グランギューレ");
    assertThat(card.getSearchReading()).isEqualTo("テンクウノシュゴシャグランギューレ");

    var side = dsl.selectFrom(CARD_SIDE).where(CARD_SIDE.CARD_ID.eq(card.getId())).fetchSingle();
    assertThat(side.getNameReading()).isEqualTo("てんくうのしゅごしゃグラン・ギューレ");
    List<CardDataJson.RubySegmentJson> ruby =
        objectMapper.readValue(
            side.getNameRuby().data(),
            objectMapper
                .getTypeFactory()
                .constructCollectionType(List.class, CardDataJson.RubySegmentJson.class));
    assertThat(ruby)
        .containsExactly(
            new CardDataJson.RubySegmentJson("天空", "てんくう"),
            new CardDataJson.RubySegmentJson("の", null),
            new CardDataJson.RubySegmentJson("守護者", "しゅごしゃ"),
            new CardDataJson.RubySegmentJson("グラン・ギューレ", null));
  }

  @Test
  void twinpactSearchReadingCombinesSides() {
    var card = dsl.selectFrom(CARD).where(CARD.NAME.eq("ハザード・オウ禍武斗／禍武斗の轟印")).fetchOne();
    assertThat(card).isNotNull();
    assertThat(card.getSearchReading()).isEqualTo("ハザードオウカブトカブトノゴウイン");
  }

  @Test
  void searchReadingFallsBackToNameWithoutReading() {
    var card = dsl.selectFrom(CARD).where(CARD.NAME.eq("火 ジョーカード")).fetchOne();
    assertThat(card).isNotNull();
    assertThat(card.getSearchReading()).isEqualTo("火ジョーカード");
    var side = dsl.selectFrom(CARD_SIDE).where(CARD_SIDE.CARD_ID.eq(card.getId())).fetchSingle();
    assertThat(side.getNameReading()).isNull();
    assertThat(side.getNameRuby()).isNull();
  }

  @Test
  void colorlessCardCivGroupHasEmptyCivilizationIds() {
    var card = dsl.selectFrom(CARD).where(CARD.NAME.eq("「武」の頂 マキシマム・ザ・マックス")).fetchOne();
    assertThat(card).isNotNull();

    var civGroups =
        dsl.selectFrom(CARD_CIV_GROUP).where(CARD_CIV_GROUP.CARD_ID.eq(card.getId())).fetch();

    assertThat(civGroups).hasSize(1);
    assertThat(civGroups.getFirst().getCivilizationIds()).isEmpty();
    assertThat(civGroups.getFirst().getIncludesColorlessSide()).isTrue();
  }

  @Test
  void twinpactCivGroupIsUnion() {
    var card = dsl.selectFrom(CARD).where(CARD.NAME.eq("ハザード・オウ禍武斗／禍武斗の轟印")).fetchOne();
    assertThat(card).isNotNull();
    assertThat(card.getIsTwinpact()).isTrue();

    var civGroups =
        dsl.selectFrom(CARD_CIV_GROUP).where(CARD_CIV_GROUP.CARD_ID.eq(card.getId())).fetch();
    assertThat(civGroups).hasSize(1);
    assertThat(civGroups.getFirst().getCivilizationIds()).containsExactly((short) 5);
  }

  @Test
  void nonTwinpactMultiSideHasOneGroupPerSide() {
    var card = dsl.selectFrom(CARD).where(CARD.NAME.eq("時空の勇躍ディアナ/閃光の覚醒者エル・ディアナ")).fetchOne();
    assertThat(card).isNotNull();
    assertThat(card.getIsTwinpact()).isFalse();

    var sides =
        dsl.selectFrom(CARD_SIDE)
            .where(CARD_SIDE.CARD_ID.eq(card.getId()))
            .orderBy(CARD_SIDE.SIDE_ORDER)
            .fetch();
    assertThat(sides).hasSize(2);

    var civGroups =
        dsl.selectFrom(CARD_CIV_GROUP).where(CARD_CIV_GROUP.CARD_ID.eq(card.getId())).fetch();
    assertThat(civGroups).hasSize(2);
  }

  @Test
  void printingAbilitiesImported() {
    var printing =
        dsl.selectFrom(PRINTING).where(PRINTING.OFFICIAL_SITE_ID.eq("dm01-001")).fetchOne();
    assertThat(printing).isNotNull();
    assertThat(printing.getCollectorNumber()).isEqualTo("DM1 1/110");

    var printingSides =
        dsl.selectFrom(PRINTING_SIDE).where(PRINTING_SIDE.PRINTING_ID.eq(printing.getId())).fetch();
    assertThat(printingSides).hasSize(1);

    var abilities =
        dsl.selectFrom(PRINTING_SIDE_ABILITY)
            .where(PRINTING_SIDE_ABILITY.PRINTING_SIDE_ID.eq(printingSides.getFirst().getId()))
            .orderBy(PRINTING_SIDE_ABILITY.POSITION)
            .fetch();
    assertThat(abilities).hasSize(2);
    assertThat(abilities.getFirst().getPosition()).isZero();
    assertThat(abilities.get(1).getPosition()).isEqualTo((short) 1);
  }

  @Test
  void productTypesImportedFromJson() {
    var productTypes = dsl.select(PRODUCT_TYPE.NAME).from(PRODUCT_TYPE).fetchSet(PRODUCT_TYPE.NAME);
    assertThat(productTypes)
        .containsExactlyInAnyOrder(
            "expansion", "special", "deck", "promo", "promo_deck", "starter", "art");
  }

  @Test
  void idempotentImport() {
    int cardCountBefore = dsl.fetchCount(CARD);
    int printingCountBefore = dsl.fetchCount(PRINTING);
    var printingSideIdsBefore =
        dsl.select(PRINTING_SIDE.ID).from(PRINTING_SIDE).fetchSet(PRINTING_SIDE.ID);
    var civGroupIdsBefore =
        dsl.select(CARD_CIV_GROUP.ID).from(CARD_CIV_GROUP).fetchSet(CARD_CIV_GROUP.ID);
    int abilityLinksBefore = dsl.fetchCount(PRINTING_SIDE_ABILITY);
    var sequencesBefore = sequenceValues();

    importService.importCardData(data);

    assertThat(dsl.fetchCount(CARD)).isEqualTo(cardCountBefore);
    assertThat(dsl.fetchCount(PRINTING)).isEqualTo(printingCountBefore);
    assertThat(dsl.fetchCount(PRINTING_SIDE_ABILITY)).isEqualTo(abilityLinksBefore);
    assertThat(dsl.select(PRINTING_SIDE.ID).from(PRINTING_SIDE).fetchSet(PRINTING_SIDE.ID))
        .isEqualTo(printingSideIdsBefore);
    assertThat(dsl.select(CARD_CIV_GROUP.ID).from(CARD_CIV_GROUP).fetchSet(CARD_CIV_GROUP.ID))
        .isEqualTo(civGroupIdsBefore);
    assertThat(sequenceValues()).isEqualTo(sequencesBefore);
  }

  @Test
  void reimportWithChangesOnlyDrawsIdsForNewRows() {
    var printing = data.printings().getFirst();
    var printingSide = printing.sides().getFirst();
    var card =
        data.cards().stream()
            .filter(c -> c.name().equals(printing.cardName()))
            .findFirst()
            .orElseThrow();
    var cardSide = card.sides().getFirst();
    String newRace = "テスト・レース";

    var changedPrintingSide =
        new CardDataJson.PrintingSideJson(
            printingSide.sideOrder(),
            "changed flavor text",
            printingSide.imageFilename(),
            printingSide.abilities());
    var changedPrinting =
        new CardDataJson.PrintingJson(
            printing.officialSiteId(),
            printing.cardName(),
            printing.setCode(),
            printing.collectorNumber(),
            printing.rarity(),
            printing.illustrator(),
            replaceFirst(printing.sides(), changedPrintingSide));
    var changedCardSide =
        new CardDataJson.CardSideJson(
            cardSide.sideOrder(),
            cardSide.name(),
            cardSide.cost(),
            cardSide.costIsInfinity(),
            cardSide.power(),
            cardSide.powerIsInfinity(),
            cardSide.powerModifier(),
            cardSide.civilizationIds(),
            cardSide.cardTypes(),
            Stream.concat(cardSide.races().stream(), Stream.of(newRace)).toList(),
            cardSide.nameReading(),
            cardSide.nameRuby());
    var changedCard =
        new CardDataJson.CardJson(
            card.name(),
            card.isTwinpact(),
            card.deckZone(),
            replaceFirst(card.sides(), changedCardSide),
            card.sortCost(),
            card.sortPower(),
            card.sortPowerModifier(),
            card.sortCivilization());
    var changedData =
        new CardDataJson(
            data.setGroups(),
            data.cardSets(),
            data.cards().stream().map(c -> c == card ? changedCard : c).toList(),
            data.printings().stream().map(p -> p == printing ? changedPrinting : p).toList(),
            data.cardAliases(),
            data.setAliases(),
            data.rarities(),
            data.cardCivGroups());

    Integer printingSideId =
        dsl.select(PRINTING_SIDE.ID)
            .from(PRINTING_SIDE)
            .join(PRINTING)
            .on(PRINTING.ID.eq(PRINTING_SIDE.PRINTING_ID))
            .where(PRINTING.OFFICIAL_SITE_ID.eq(printing.officialSiteId()))
            .fetchOne(PRINTING_SIDE.ID);
    var sequencesBefore = sequenceValues();

    importService.importCardData(changedData);

    var updatedSide =
        dsl.selectFrom(PRINTING_SIDE).where(PRINTING_SIDE.ID.eq(printingSideId)).fetchOne();
    assertThat(updatedSide).isNotNull();
    assertThat(updatedSide.getFlavorText()).isEqualTo("changed flavor text");
    assertThat(dsl.fetchCount(RACE, RACE.NAME.eq(newRace))).isEqualTo(1);

    var expectedSequences = new HashMap<>(sequencesBefore);
    expectedSequences.put("race_id_seq", sequencesBefore.get("race_id_seq") + 1);
    assertThat(sequenceValues()).isEqualTo(expectedSequences);
  }

  private Map<String, Long> sequenceValues() {
    Map<String, Long> values = new HashMap<>();
    dsl.resultQuery("SELECT sequencename, last_value FROM pg_sequences WHERE schemaname = 'public'")
        .fetch()
        .forEach(r -> values.put(r.get(0, String.class), r.get(1, Long.class)));
    return values;
  }

  private static <T> List<T> replaceFirst(List<T> list, T replacement) {
    var copy = new ArrayList<>(list);
    copy.set(0, replacement);
    return copy;
  }

  @Test
  void raritiesHaveSortOrder() {
    var rarities = dsl.selectFrom(RARITY).orderBy(RARITY.SORT_ORDER).fetch();
    assertThat(rarities).isNotEmpty();
    assertThat(rarities.getFirst().getName()).isEqualTo("NONE");
    assertThat(rarities.get(1).getName()).isEqualTo("C");
  }

  @Test
  void printingWithNullRarity() {
    long nullRarityCount = dsl.fetchCount(PRINTING, PRINTING.RARITY_ID.isNull());
    assertThat(nullRarityCount).isGreaterThan(0);
  }

  @Nested
  class AliasProcessing {

    private int insertTestCard(String name) {
      dsl.insertInto(CARD)
          .columns(CARD.NAME, CARD.IS_TWINPACT, CARD.DECK_ZONE)
          .values(name, false, "main")
          .onConflict(CARD.NAME)
          .doNothing()
          .execute();
      return dsl.select(CARD.ID).from(CARD).where(CARD.NAME.eq(name)).fetchOne(CARD.ID);
    }

    private int insertTestPrinting(String officialSiteId, int cardId) {
      int setId = dsl.select(CARD_SET.ID).from(CARD_SET).limit(1).fetchOne(CARD_SET.ID);
      dsl.insertInto(PRINTING)
          .columns(PRINTING.OFFICIAL_SITE_ID, PRINTING.CARD_ID, PRINTING.SET_ID)
          .values(officialSiteId, cardId, setId)
          .onConflict(PRINTING.OFFICIAL_SITE_ID)
          .doNothing()
          .execute();
      return dsl.select(PRINTING.ID)
          .from(PRINTING)
          .where(PRINTING.OFFICIAL_SITE_ID.eq(officialSiteId))
          .fetchOne(PRINTING.ID);
    }

    @Test
    void simpleRenamePreservesId() {
      int cardId = insertTestCard("__test_old_name__");

      importService.importCardData(
          new CardDataJson(
              List.of(),
              List.of(),
              List.of(),
              List.of(),
              List.of(new CardDataJson.CardAliasJson("__test_old_name__", "__test_new_name__")),
              List.of(),
              List.of(),
              List.of()));

      assertThat(dsl.fetchCount(CARD, CARD.NAME.eq("__test_old_name__"))).isZero();
      var renamed = dsl.selectFrom(CARD).where(CARD.NAME.eq("__test_new_name__")).fetchOne();
      assertThat(renamed).isNotNull();
      assertThat(renamed.getId()).isEqualTo(cardId);

      // Cleanup
      dsl.deleteFrom(CARD).where(CARD.ID.eq(cardId)).execute();
    }

    @Test
    void aliasForNonexistentCardIsNoOp() {
      int countBefore = dsl.fetchCount(CARD);

      importService.importCardData(
          new CardDataJson(
              List.of(),
              List.of(),
              List.of(),
              List.of(),
              List.of(new CardDataJson.CardAliasJson("__nonexistent_old__", "__nonexistent_new__")),
              List.of(),
              List.of(),
              List.of()));

      assertThat(dsl.fetchCount(CARD)).isEqualTo(countBefore);
    }

    @Test
    void mergePrintingsRePointedToSurvivor() {
      int oldCardId = insertTestCard("__test_merge_old__");
      int survivorCardId = insertTestCard("__test_merge_survivor__");
      int printingId = insertTestPrinting("__test-merge-001__", oldCardId);

      importService.importCardData(
          new CardDataJson(
              List.of(),
              List.of(),
              List.of(),
              List.of(),
              List.of(
                  new CardDataJson.CardAliasJson("__test_merge_old__", "__test_merge_survivor__")),
              List.of(),
              List.of(),
              List.of()));

      // Old card should be deleted
      assertThat(dsl.fetchCount(CARD, CARD.ID.eq(oldCardId))).isZero();

      // Printing should now point to survivor
      var cardId =
          dsl.selectFrom(PRINTING).where(PRINTING.ID.eq(printingId)).fetchOne(PRINTING.CARD_ID);
      assertThat(cardId).isEqualTo(survivorCardId);

      // Cleanup
      dsl.deleteFrom(PRINTING).where(PRINTING.ID.eq(printingId)).execute();
      dsl.deleteFrom(CARD).where(CARD.ID.eq(survivorCardId)).execute();
    }

    @Test
    void mergeHandlesPrivateTagConflict() {
      int oldCardId = insertTestCard("__test_tag_old__");
      int survivorCardId = insertTestCard("__test_tag_survivor__");

      // Create a user and private tag
      UUID userId =
          dsl.insertInto(APP_USER)
              .columns(APP_USER.USERNAME, APP_USER.PASSWORD_HASH, APP_USER.DISPLAY_NAME)
              .values("__test_tag_user__", "hash", "Test")
              .returning(APP_USER.ID)
              .fetchOne(APP_USER.ID);
      int tagId =
          dsl.insertInto(PRIVATE_TAG)
              .columns(PRIVATE_TAG.USER_ID, PRIVATE_TAG.NAME)
              .values(userId, "__test_tag__")
              .returning(PRIVATE_TAG.ID)
              .fetchOne(PRIVATE_TAG.ID);

      // Both cards have the same tag
      dsl.insertInto(CARD_PRIVATE_TAG)
          .columns(CARD_PRIVATE_TAG.CARD_ID, CARD_PRIVATE_TAG.PRIVATE_TAG_ID)
          .values(oldCardId, tagId)
          .execute();
      dsl.insertInto(CARD_PRIVATE_TAG)
          .columns(CARD_PRIVATE_TAG.CARD_ID, CARD_PRIVATE_TAG.PRIVATE_TAG_ID)
          .values(survivorCardId, tagId)
          .execute();

      importService.importCardData(
          new CardDataJson(
              List.of(),
              List.of(),
              List.of(),
              List.of(),
              List.of(new CardDataJson.CardAliasJson("__test_tag_old__", "__test_tag_survivor__")),
              List.of(),
              List.of(),
              List.of()));

      // Old card deleted, survivor retains tag
      assertThat(dsl.fetchCount(CARD, CARD.ID.eq(oldCardId))).isZero();
      assertThat(
              dsl.fetchCount(
                  CARD_PRIVATE_TAG,
                  CARD_PRIVATE_TAG
                      .CARD_ID
                      .eq(survivorCardId)
                      .and(CARD_PRIVATE_TAG.PRIVATE_TAG_ID.eq(tagId))))
          .isEqualTo(1);

      // Cleanup
      dsl.deleteFrom(CARD_PRIVATE_TAG).where(CARD_PRIVATE_TAG.CARD_ID.eq(survivorCardId)).execute();
      dsl.deleteFrom(PRIVATE_TAG).where(PRIVATE_TAG.ID.eq(tagId)).execute();
      dsl.deleteFrom(CARD).where(CARD.ID.eq(survivorCardId)).execute();
      dsl.deleteFrom(APP_USER).where(APP_USER.ID.eq(userId)).execute();
    }

    @Test
    void mergePrintingSidesRePointedToSurvivorSides() {
      int oldCardId = insertTestCard("__test_ps_old__");
      int survivorCardId = insertTestCard("__test_ps_survivor__");

      int oldSideId =
          dsl.insertInto(CARD_SIDE)
              .columns(CARD_SIDE.CARD_ID, CARD_SIDE.SIDE_ORDER, CARD_SIDE.NAME)
              .values(oldCardId, (short) 0, "__old_side__")
              .returning(CARD_SIDE.ID)
              .fetchOne(CARD_SIDE.ID);
      int survivorSideId =
          dsl.insertInto(CARD_SIDE)
              .columns(CARD_SIDE.CARD_ID, CARD_SIDE.SIDE_ORDER, CARD_SIDE.NAME)
              .values(survivorCardId, (short) 0, "__survivor_side__")
              .returning(CARD_SIDE.ID)
              .fetchOne(CARD_SIDE.ID);

      int printingId = insertTestPrinting("__test-ps-001__", oldCardId);
      int printingSideId =
          dsl.insertInto(PRINTING_SIDE)
              .columns(PRINTING_SIDE.PRINTING_ID, PRINTING_SIDE.CARD_SIDE_ID)
              .values(printingId, oldSideId)
              .returning(PRINTING_SIDE.ID)
              .fetchOne(PRINTING_SIDE.ID);

      importService.importCardData(
          new CardDataJson(
              List.of(),
              List.of(),
              List.of(),
              List.of(),
              List.of(new CardDataJson.CardAliasJson("__test_ps_old__", "__test_ps_survivor__")),
              List.of(),
              List.of(),
              List.of()));

      assertThat(dsl.fetchCount(CARD, CARD.ID.eq(oldCardId))).isZero();
      var actualCardSideId =
          dsl.selectFrom(PRINTING_SIDE)
              .where(PRINTING_SIDE.ID.eq(printingSideId))
              .fetchOne(PRINTING_SIDE.CARD_SIDE_ID);
      assertThat(actualCardSideId).isEqualTo(survivorSideId);

      // Cleanup
      dsl.deleteFrom(PRINTING).where(PRINTING.ID.eq(printingId)).execute();
      dsl.deleteFrom(CARD).where(CARD.ID.eq(survivorCardId)).execute();
    }

    @Test
    void mergeSumsDeckVersionEntryQuantities() {
      int oldCardId = insertTestCard("__test_deck_old__");
      int survivorCardId = insertTestCard("__test_deck_survivor__");

      // Create user → deck → deck_version
      UUID userId =
          dsl.insertInto(APP_USER)
              .columns(APP_USER.USERNAME, APP_USER.PASSWORD_HASH, APP_USER.DISPLAY_NAME)
              .values("__test_deck_user__", "hash", "Test")
              .returning(APP_USER.ID)
              .fetchOne(APP_USER.ID);
      UUID deckId =
          dsl.insertInto(DECK)
              .columns(DECK.USER_ID, DECK.NAME)
              .values(userId, "__test_deck__")
              .returning(DECK.ID)
              .fetchOne(DECK.ID);
      UUID deckVersionId =
          dsl.insertInto(DECK_VERSION)
              .columns(DECK_VERSION.DECK_ID, DECK_VERSION.IS_DRAFT)
              .values(deckId, true)
              .returning(DECK_VERSION.ID)
              .fetchOne(DECK_VERSION.ID);

      // Both cards in same deck version (no printing specified)
      dsl.insertInto(DECK_VERSION_ENTRY)
          .columns(
              DECK_VERSION_ENTRY.DECK_VERSION_ID,
              DECK_VERSION_ENTRY.CARD_ID,
              DECK_VERSION_ENTRY.QUANTITY)
          .values(deckVersionId, oldCardId, 2)
          .execute();
      dsl.insertInto(DECK_VERSION_ENTRY)
          .columns(
              DECK_VERSION_ENTRY.DECK_VERSION_ID,
              DECK_VERSION_ENTRY.CARD_ID,
              DECK_VERSION_ENTRY.QUANTITY)
          .values(deckVersionId, survivorCardId, 3)
          .execute();

      importService.importCardData(
          new CardDataJson(
              List.of(),
              List.of(),
              List.of(),
              List.of(),
              List.of(
                  new CardDataJson.CardAliasJson("__test_deck_old__", "__test_deck_survivor__")),
              List.of(),
              List.of(),
              List.of()));

      // Old card deleted
      assertThat(dsl.fetchCount(CARD, CARD.ID.eq(oldCardId))).isZero();

      // Survivor's entry should have summed quantity (2 + 3 = 5)
      var entryQuantity =
          dsl.selectFrom(DECK_VERSION_ENTRY)
              .where(DECK_VERSION_ENTRY.DECK_VERSION_ID.eq(deckVersionId))
              .and(DECK_VERSION_ENTRY.CARD_ID.eq(survivorCardId))
              .fetchOne(DECK_VERSION_ENTRY.QUANTITY);
      assertThat(entryQuantity).isEqualTo(5);

      // Only one entry for this deck version
      assertThat(
              dsl.fetchCount(
                  DECK_VERSION_ENTRY, DECK_VERSION_ENTRY.DECK_VERSION_ID.eq(deckVersionId)))
          .isEqualTo(1);

      // Cleanup
      dsl.deleteFrom(DECK).where(DECK.ID.eq(deckId)).execute();
      dsl.deleteFrom(CARD).where(CARD.ID.eq(survivorCardId)).execute();
      dsl.deleteFrom(APP_USER).where(APP_USER.ID.eq(userId)).execute();
    }
  }
}
