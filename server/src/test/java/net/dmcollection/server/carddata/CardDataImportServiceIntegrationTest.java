package net.dmcollection.server.carddata;

import static net.dmcollection.server.jooq.generated.card_data.CardData.CARD_DATA;
import static net.dmcollection.server.jooq.generated.card_data.Tables.ABILITY;
import static net.dmcollection.server.jooq.generated.card_data.Tables.CARD;
import static net.dmcollection.server.jooq.generated.card_data.Tables.CARD_CIV_GROUP;
import static net.dmcollection.server.jooq.generated.card_data.Tables.CARD_SIDE;
import static net.dmcollection.server.jooq.generated.card_data.Tables.CARD_SIDE_CARD_TYPE;
import static net.dmcollection.server.jooq.generated.card_data.Tables.PRINTING;
import static net.dmcollection.server.jooq.generated.card_data.Tables.PRINTING_SIDE;
import static net.dmcollection.server.jooq.generated.card_data.Tables.PRINTING_SIDE_ABILITY;
import static net.dmcollection.server.jooq.generated.card_data.Tables.RARITY;
import static net.dmcollection.server.jooq.generated.public_.Tables.CARD_DATA_IMPORT;
import static net.dmcollection.server.jooq.generated.public_.Tables.CARD_PRIVATE_TAG;
import static net.dmcollection.server.jooq.generated.public_.Tables.CARD_SEARCH;
import static net.dmcollection.server.jooq.generated.public_.Tables.COLLECTION_ENTRY;
import static net.dmcollection.server.jooq.generated.public_.Tables.COLLECTION_HISTORY_ENTRY;
import static net.dmcollection.server.jooq.generated.public_.Tables.DECK;
import static net.dmcollection.server.jooq.generated.public_.Tables.DECK_VERSION;
import static net.dmcollection.server.jooq.generated.public_.Tables.DECK_VERSION_ENTRY;
import static net.dmcollection.server.jooq.generated.public_.Tables.PRINTING_PRIVATE_TAG;
import static net.dmcollection.server.jooq.generated.public_.Tables.PRIVATE_TAG;
import static net.dmcollection.server.jooq.generated.public_.Tables.WISHLIST;
import static net.dmcollection.server.jooq.generated.public_.Tables.WISHLIST_ENTRY;
import static net.dmcollection.server.testutils.DatasetBuilder.row;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.dmcollection.server.IntegrationTestBase;
import net.dmcollection.server.jooq.generated.card_data.tables.records.CardRecord;
import net.dmcollection.server.testutils.DatasetBuilder;
import net.dmcollection.server.user.User;
import org.jooq.Table;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Transactional
class CardDataImportServiceIntegrationTest extends IntegrationTestBase {

  @Autowired CardDataImportService importService;
  @Autowired JsonMapper jsonMapper;
  @Autowired PlatformTransactionManager transactionManager;

  @TempDir Path tempDir;

  private ImportResult importData(DatasetBuilder dataset) {
    return importService.importCardData(dataset.write(tempDir));
  }

  /** Runs the import in a savepoint, so the test can go on after it fails. */
  private void importInSavepoint(DatasetBuilder dataset) {
    TransactionTemplate nested = new TransactionTemplate(transactionManager);
    nested.setPropagationBehavior(TransactionDefinition.PROPAGATION_NESTED);
    Path file = dataset.write(tempDir);
    nested.executeWithoutResult(_ -> importService.importCardData(file));
  }

  private String cardName(int id) {
    return dsl.select(CARD.NAME).from(CARD).where(CARD.ID.eq(id)).fetchOne(CARD.NAME);
  }

  @Nested
  class FullDataset {

    private Path cardDataFile() throws Exception {
      Path file = tempDir.resolve("card-data.json");
      try (InputStream is =
          getClass().getResourceAsStream("/net/dmcollection/card-data/json/card-data.json")) {
        Files.copy(is, file);
      }
      return file;
    }

    @Test
    void importsAllTablesAndDerivedData() throws Exception {
      Path file = cardDataFile();
      ImportResult result = importService.importCardData(file);

      assertThat(result.skipped()).isFalse();
      JsonNode tables = jsonMapper.readTree(file.toFile()).get("tables");
      for (Table<?> table : CARD_DATA.getTables()) {
        int expected = tables.get(table.getName()).size();
        assertThat(dsl.fetchCount(table)).as(table.getName()).isEqualTo(expected);
        assertThat(result.changes().get(table.getName()).inserted())
            .as(table.getName())
            .isEqualTo(expected);
      }
      assertThat(dsl.fetchCount(CARD_SEARCH)).isEqualTo(dsl.fetchCount(CARD));

      // single-sided card with all its parts
      CardRecord card = dsl.selectFrom(CARD).where(CARD.NAME.eq("天空の守護者グラン・ギューレ")).fetchOne();
      assertThat(card).isNotNull();
      assertThat(card.getIsTwinpact()).isFalse();
      assertThat(card.getSortCost()).isEqualTo(6);
      assertThat(card.getSortPower()).isEqualTo(9000);
      assertThat(card.getDeckZone()).isEqualTo("main");
      assertThat(card.getSortCivilization()).containsExactly(1);
      var side = dsl.selectFrom(CARD_SIDE).where(CARD_SIDE.CARD_ID.eq(card.getId())).fetchSingle();
      assertThat(side.getNameReading()).isEqualTo("てんくうのしゅごしゃグラン・ギューレ");
      assertThat(side.getCivilizationIds()).containsExactly(1);
      assertThat(side.getCostFilter()).isEqualTo(6);
      assertThat(jsonMapper.readTree(side.getNameRuby().data()))
          .isEqualTo(
              jsonMapper.readTree(
                  """
                  [{"text":"天空","ruby":"てんくう"},{"text":"の","ruby":null},
                   {"text":"守護者","ruby":"しゅごしゃ"},{"text":"グラン・ギューレ","ruby":null}]
                  """));
      assertThat(
              dsl.fetchCount(
                  CARD_SIDE_CARD_TYPE, CARD_SIDE_CARD_TYPE.CARD_SIDE_ID.eq(side.getId())))
          .isEqualTo(1);
      var civGroup =
          dsl.selectFrom(CARD_CIV_GROUP)
              .where(CARD_CIV_GROUP.CARD_ID.eq(card.getId()))
              .fetchSingle();
      assertThat(civGroup.getCivilizationIds()).containsExactly(1);
      assertThat(civGroup.getCivCount()).isEqualTo(1);

      // card_search
      var search =
          dsl.selectFrom(CARD_SEARCH).where(CARD_SEARCH.CARD_ID.eq(card.getId())).fetchSingle();
      assertThat(search.getSearchName()).isEqualTo("天空ノ守護者グランギューレ");
      assertThat(search.getSearchReading()).isEqualTo("テンクウノシュゴシャグランギューレ");
      assertThat(searchReading("ハザード・オウ禍武斗／禍武斗の轟印")).isEqualTo("ハザードオウカブトカブトノゴウイン");
      assertThat(searchReading("火 ジョーカード")).isEqualTo("火ジョーカード");

      // printing with its abilities
      var printing = dsl.selectFrom(PRINTING).where(PRINTING.DM_ID.eq("dm01-001")).fetchSingle();
      assertThat(printing.getTakaratomyId()).isEqualTo("dm01-001");
      assertThat(printing.getCollectorNumber()).isEqualTo("DM1 1/110");
      var printingSide =
          dsl.selectFrom(PRINTING_SIDE)
              .where(PRINTING_SIDE.PRINTING_ID.eq(printing.getId()))
              .fetchSingle();
      assertThat(
              dsl.selectFrom(PRINTING_SIDE_ABILITY)
                  .where(PRINTING_SIDE_ABILITY.PRINTING_SIDE_ID.eq(printingSide.getId()))
                  .orderBy(PRINTING_SIDE_ABILITY.POSITION)
                  .fetch(PRINTING_SIDE_ABILITY.POSITION))
          .containsExactly(0, 1);
      assertThat(dsl.fetchCount(PRINTING, PRINTING.RARITY_ID.isNull())).isPositive();
      assertThat(
              dsl.select(RARITY.NAME)
                  .from(RARITY)
                  .orderBy(RARITY.SORT_ORDER)
                  .limit(1)
                  .fetchOne(RARITY.NAME))
          .isEqualTo("C");

      // a second import of the same file is skipped
      assertThat(importService.importCardData(file).skipped()).isTrue();
      assertThat(dsl.fetchCount(CARD_DATA_IMPORT)).isEqualTo(1);
    }

    private String searchReading(String cardName) {
      return dsl.select(CARD_SEARCH.SEARCH_READING)
          .from(CARD_SEARCH)
          .join(CARD)
          .on(CARD.ID.eq(CARD_SEARCH.CARD_ID))
          .where(CARD.NAME.eq(cardName))
          .fetchSingle(CARD_SEARCH.SEARCH_READING);
    }
  }

  @Nested
  class Snapshot {

    @Test
    void insertsUpdatesAndDeletesRows() {
      DatasetBuilder dataset = DatasetBuilder.base();
      importData(dataset);

      dataset.set("card", 1, "name", "Card A2");
      dataset.set("card_side", 1, "name", "Card A2");
      dataset.set("card_set", 1, "code", "dm01x");
      dataset.set("rarity", 1, "sort_order", 3);
      dataset.set("rarity", 2, "sort_order", 1); // swapped: needs deferred unique checks
      dataset.removePrinting(3).removeCard(3);
      dataset.card(4, "Card D").printing(4, 4);
      dataset.put("ability", row("id", 2, "text", "W・ブレイカー", "search_text", "W・ブレイカー"));
      dataset.put(
          "printing_side_ability",
          row("printing_side_id", 4, "ability_id", 2, "position", 1, "indent_level", 1));
      dataset.dataVersion("2026-12-02");
      ImportResult result = importData(dataset);

      assertThat(cardName(1)).isEqualTo("Card A2");
      assertThat(cardName(3)).isNull();
      assertThat(cardName(4)).isEqualTo("Card D");
      assertThat(dsl.fetchCount(PRINTING)).isEqualTo(3);
      assertThat(dsl.fetchCount(PRINTING_SIDE_ABILITY)).isEqualTo(4);
      assertThat(dsl.selectFrom(RARITY).orderBy(RARITY.SORT_ORDER).fetch(RARITY.NAME))
          .containsExactly("R", "C");
      assertThat(
              dsl.select(CARD_SEARCH.SEARCH_NAME)
                  .from(CARD_SEARCH)
                  .orderBy(CARD_SEARCH.CARD_ID)
                  .fetch(CARD_SEARCH.SEARCH_NAME))
          .containsExactly("carda2", "cardb", "cardd");

      assertThat(result.changes()).containsEntry("card", new TableChanges(1, 1, 1));
      assertThat(result.changes()).containsEntry("printing", new TableChanges(1, 0, 1));
      assertThat(result.changes()).containsEntry("rarity", new TableChanges(0, 2, 0));
      assertThat(result.changes()).containsEntry("ability", new TableChanges(1, 0, 0));
      // card 3's card_search row went with it (ON DELETE CASCADE)
      assertThat(result.changes()).containsEntry("card_search", new TableChanges(1, 1, 0));
      assertThat(dsl.fetchCount(CARD_DATA_IMPORT)).isEqualTo(2);
    }

    @Test
    void reimportOfSameContentWritesNothing() {
      DatasetBuilder dataset = DatasetBuilder.base();
      importData(dataset);
      var before =
          dsl.select(CARD.ID, CARD.NAME).from(CARD).orderBy(CARD.ID).fetchMap(CARD.ID, CARD.NAME);

      ImportResult result = importData(dataset.dataVersion("2026-12-02"));

      assertThat(result.skipped()).isFalse();
      assertThat(result.hasChanges()).isFalse();
      assertThat(dsl.select(CARD.ID, CARD.NAME).from(CARD).fetchMap(CARD.ID, CARD.NAME))
          .isEqualTo(before);
    }

    @Test
    void sameFileIsSkipped() {
      Path file = DatasetBuilder.base().write(tempDir);
      importService.importCardData(file);

      ImportResult second = importService.importCardData(file);

      assertThat(second.skipped()).isTrue();
      assertThat(dsl.fetchCount(CARD_DATA_IMPORT)).isEqualTo(1);
    }

    @Test
    void rowWithoutReferencesIsDeletedWithoutRedirect() {
      DatasetBuilder dataset = DatasetBuilder.base();
      dataset.put("ability", row("id", 2, "text", "unused", "search_text", "unused"));
      importData(dataset);

      importData(dataset.remove("ability", 2).dataVersion("2026-12-02"));

      assertThat(dsl.select(ABILITY.ID).from(ABILITY).fetch(ABILITY.ID)).containsExactly(1);
    }

    @Test
    void ignoresUnknownTablesFieldsAndNextIds() {
      DatasetBuilder dataset = DatasetBuilder.base();
      dataset.put("future_table", row("id", 1, "whatever", "x"));
      dataset.set("card", 1, "future_column", List.of(1, 2));
      dataset.extraField("future_field", Map.of("a", 1));
      dataset.formatVersion("3.7.0");

      ImportResult result = importData(dataset);

      assertThat(result.changes()).doesNotContainKey("future_table");
      assertThat(cardName(1)).isEqualTo("Card A");
    }
  }

  @Nested
  class Redirects {

    private User user;
    private UUID deckVersionId;
    private int wishlistId;

    private void createUserData() {
      user = createUser("import-");
      UUID deckId =
          dsl.insertInto(DECK)
              .set(DECK.USER_ID, user.getId())
              .set(DECK.NAME, "deck")
              .returning(DECK.ID)
              .fetchSingle(DECK.ID);
      deckVersionId =
          dsl.insertInto(DECK_VERSION)
              .set(DECK_VERSION.DECK_ID, deckId)
              .set(DECK_VERSION.IS_DRAFT, true)
              .returning(DECK_VERSION.ID)
              .fetchSingle(DECK_VERSION.ID);
      wishlistId =
          dsl.insertInto(WISHLIST)
              .set(WISHLIST.USER_ID, user.getId())
              .returning(WISHLIST.ID)
              .fetchSingle(WISHLIST.ID);
    }

    private int createTag(String name) {
      return dsl.insertInto(PRIVATE_TAG)
          .set(PRIVATE_TAG.USER_ID, user.getId())
          .set(PRIVATE_TAG.NAME, name)
          .returning(PRIVATE_TAG.ID)
          .fetchSingle(PRIVATE_TAG.ID);
    }

    private void deckEntry(int cardId, Integer printingId, int quantity) {
      dsl.insertInto(DECK_VERSION_ENTRY)
          .set(DECK_VERSION_ENTRY.DECK_VERSION_ID, deckVersionId)
          .set(DECK_VERSION_ENTRY.CARD_ID, cardId)
          .set(DECK_VERSION_ENTRY.PRINTING_ID, printingId)
          .set(DECK_VERSION_ENTRY.QUANTITY, quantity)
          .execute();
    }

    private void wishlistEntry(int cardId, Integer printingId, int quantity) {
      dsl.insertInto(WISHLIST_ENTRY)
          .set(WISHLIST_ENTRY.WISHLIST_ID, wishlistId)
          .set(WISHLIST_ENTRY.CARD_ID, cardId)
          .set(WISHLIST_ENTRY.PRINTING_ID, printingId)
          .set(WISHLIST_ENTRY.QUANTITY, quantity)
          .execute();
    }

    private void collectionEntry(int printingId, int quantity) {
      dsl.insertInto(COLLECTION_ENTRY)
          .set(COLLECTION_ENTRY.USER_ID, user.getId())
          .set(COLLECTION_ENTRY.PRINTING_ID, printingId)
          .set(COLLECTION_ENTRY.QUANTITY, quantity)
          .execute();
      dsl.insertInto(COLLECTION_HISTORY_ENTRY)
          .set(COLLECTION_HISTORY_ENTRY.USER_ID, user.getId())
          .set(COLLECTION_HISTORY_ENTRY.PRINTING_ID, printingId)
          .set(COLLECTION_HISTORY_ENTRY.PREVIOUS_QTY, 0)
          .set(COLLECTION_HISTORY_ENTRY.NEW_QTY, quantity)
          .execute();
    }

    @Test
    void skippedVersionsRenameAndMergeCards() {
      // v1: A, B, C
      DatasetBuilder dataset = DatasetBuilder.base();
      importData(dataset);
      createUserData();
      int tag = createTag("fav");
      dsl.insertInto(CARD_PRIVATE_TAG, CARD_PRIVATE_TAG.CARD_ID, CARD_PRIVATE_TAG.PRIVATE_TAG_ID)
          .values(2, tag)
          .values(3, tag)
          .execute();
      deckEntry(2, null, 2);
      deckEntry(3, null, 1);
      deckEntry(2, 2, 1);
      wishlistEntry(2, null, 1);
      wishlistEntry(3, null, 3);
      collectionEntry(2, 4);

      // v2 (never imported): A renamed
      dataset
          .set("card", 1, "name", "Card A renamed")
          .set("card_side", 1, "name", "Card A renamed");
      // v3: B merged into C; B's printing now belongs to C
      dataset.removeCard(2);
      dataset.set("printing", 2, "card_id", 3).set("printing_side", 2, "card_side_id", 3);
      dataset.redirect("card", 2, 3);
      ImportResult result = importData(dataset.dataVersion("2026-12-03"));

      assertThat(result.redirectsApplied()).isEqualTo(1);
      assertThat(cardName(1)).isEqualTo("Card A renamed");
      assertThat(cardName(2)).isNull();
      assertThat(
              dsl.select(CARD_PRIVATE_TAG.CARD_ID)
                  .from(CARD_PRIVATE_TAG)
                  .where(CARD_PRIVATE_TAG.PRIVATE_TAG_ID.eq(tag))
                  .fetch(CARD_PRIVATE_TAG.CARD_ID))
          .containsExactly(3);
      assertThat(
              dsl.select(
                      DECK_VERSION_ENTRY.CARD_ID,
                      DECK_VERSION_ENTRY.PRINTING_ID,
                      DECK_VERSION_ENTRY.QUANTITY)
                  .from(DECK_VERSION_ENTRY)
                  .orderBy(DECK_VERSION_ENTRY.PRINTING_ID.nullsFirst())
                  .fetch(r -> r.value1() + "/" + r.value2() + "/" + r.value3()))
          .containsExactly("3/null/3", "3/2/1");
      assertThat(
              dsl.select(WISHLIST_ENTRY.CARD_ID, WISHLIST_ENTRY.QUANTITY)
                  .from(WISHLIST_ENTRY)
                  .fetch(r -> r.value1() + "/" + r.value2()))
          .containsExactly("3/4");
      assertThat(
              dsl.select(COLLECTION_ENTRY.QUANTITY)
                  .from(COLLECTION_ENTRY)
                  .fetchSingle(COLLECTION_ENTRY.QUANTITY))
          .isEqualTo(4);

      // applying the cumulative redirects again changes nothing
      ImportResult again = importData(dataset.dataVersion("2026-12-04"));
      assertThat(again.redirectsApplied()).isZero();
      assertThat(again.hasChanges()).isFalse();
    }

    @Test
    void printingRedirectMergesUserData() {
      DatasetBuilder dataset = DatasetBuilder.base();
      importData(dataset);
      createUserData();
      int tag = createTag("foil");
      dsl.insertInto(
              PRINTING_PRIVATE_TAG,
              PRINTING_PRIVATE_TAG.PRINTING_ID,
              PRINTING_PRIVATE_TAG.PRIVATE_TAG_ID)
          .values(1, tag)
          .values(2, tag)
          .execute();
      collectionEntry(1, 2);
      collectionEntry(2, 3);
      deckEntry(1, 1, 2);
      wishlistEntry(1, 1, 1);

      // printing 1 (card A) turns out to be a duplicate of printing 2 (card B)
      dataset.removePrinting(1).redirect("printing", 1, 2);
      ImportResult result = importData(dataset.dataVersion("2026-12-02"));

      assertThat(result.redirectsApplied()).isEqualTo(1);
      assertThat(dsl.fetchCount(PRINTING, PRINTING.ID.eq(1))).isZero();
      assertThat(
              dsl.select(COLLECTION_ENTRY.PRINTING_ID, COLLECTION_ENTRY.QUANTITY)
                  .from(COLLECTION_ENTRY)
                  .fetch(r -> r.value1() + "/" + r.value2()))
          .containsExactly("2/5");
      assertThat(
              dsl.select(COLLECTION_HISTORY_ENTRY.PRINTING_ID)
                  .from(COLLECTION_HISTORY_ENTRY)
                  .fetch(COLLECTION_HISTORY_ENTRY.PRINTING_ID))
          .containsOnly(2)
          .hasSize(2);
      assertThat(
              dsl.select(PRINTING_PRIVATE_TAG.PRINTING_ID)
                  .from(PRINTING_PRIVATE_TAG)
                  .fetch(PRINTING_PRIVATE_TAG.PRINTING_ID))
          .containsExactly(2);
      assertThat(
              dsl.select(DECK_VERSION_ENTRY.CARD_ID, DECK_VERSION_ENTRY.PRINTING_ID)
                  .from(DECK_VERSION_ENTRY)
                  .fetch(r -> r.value1() + "/" + r.value2()))
          .containsExactly("2/2");
      assertThat(
              dsl.select(WISHLIST_ENTRY.CARD_ID, WISHLIST_ENTRY.PRINTING_ID)
                  .from(WISHLIST_ENTRY)
                  .fetch(r -> r.value1() + "/" + r.value2()))
          .containsExactly("2/2");
    }

    @Test
    void chainedRedirectsAreFollowed() {
      DatasetBuilder dataset = DatasetBuilder.base();
      importData(dataset);
      createUserData();
      collectionEntry(1, 1);

      // 1 → 4 (a version this consumer skipped), then 4 → 2
      dataset.removePrinting(1).redirect("printing", 1, 4).redirect("printing", 4, 2);
      importData(dataset.dataVersion("2026-12-02"));

      assertThat(
              dsl.select(COLLECTION_ENTRY.PRINTING_ID)
                  .from(COLLECTION_ENTRY)
                  .fetchSingle(COLLECTION_ENTRY.PRINTING_ID))
          .isEqualTo(2);
    }

    @Test
    void removingReferencedPrintingWithoutRedirectFails() {
      DatasetBuilder dataset = DatasetBuilder.base();
      importData(dataset);
      createUserData();
      collectionEntry(3, 1);

      dataset.removePrinting(3).dataVersion("2026-12-02");

      assertThatThrownBy(() -> importInSavepoint(dataset))
          .isInstanceOf(CardDataImportException.class)
          .hasMessageContaining("printing")
          .hasMessageContaining("still referenced");
      assertThat(dsl.fetchCount(PRINTING)).isEqualTo(3);
      assertThat(dsl.fetchCount(CARD_DATA_IMPORT)).isEqualTo(1);
    }

    @Test
    void redirectTargetMissingFromSnapshotFails() {
      DatasetBuilder dataset = DatasetBuilder.base();
      importData(dataset);

      dataset.removePrinting(1).redirect("printing", 1, 99).dataVersion("2026-12-02");

      assertThatThrownBy(() -> importData(dataset))
          .isInstanceOf(CardDataImportException.class)
          .hasMessageContaining("99");
    }
  }

  @Nested
  class Rejected {

    @Test
    void unsupportedMajorVersions() {
      for (String version : List.of("2.5.0", "4.0.0")) {
        var dataset = DatasetBuilder.base().formatVersion(version);
        assertThatThrownBy(() -> importData(dataset))
            .isInstanceOf(CardDataImportException.class)
            .hasMessageContaining(version);
      }
    }

    @Test
    void missingTable() {
      var dataset = DatasetBuilder.base().withoutTable("soul");
      assertThatThrownBy(() -> importData(dataset))
          .isInstanceOf(CardDataImportException.class)
          .hasMessageContaining("soul");
    }

    @Test
    void cardDataWithoutImportRecord() {
      dsl.insertInto(CARD).set(CARD.ID, 1).set(CARD.NAME, "legacy").execute();

      var dataset = DatasetBuilder.base();
      assertThatThrownBy(() -> importData(dataset))
          .isInstanceOf(CardDataImportException.class)
          .hasMessageContaining("legacy ids");
    }
  }
}
