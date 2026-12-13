package net.dmcollection.server.carddata;

import static net.dmcollection.server.jooq.generated.Tables.ABILITY;
import static net.dmcollection.server.jooq.generated.Tables.CARD_TYPE;
import static net.dmcollection.server.jooq.generated.Tables.ILLUSTRATOR;
import static net.dmcollection.server.jooq.generated.Tables.PRINTING_SIDE_ABILITY;
import static net.dmcollection.server.jooq.generated.Tables.PRODUCT_TYPE;
import static net.dmcollection.server.jooq.generated.Tables.RACE;

import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import net.dmcollection.server.carddata.CardDataJson.CardSetJson;
import net.dmcollection.server.carddata.CardDataJson.PrintingJson;
import org.jooq.DSLContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

@Service
public class CardDataImportService {

  private static final Logger log = LoggerFactory.getLogger(CardDataImportService.class);

  private final DSLContext dsl;
  private final JsonMapper jsonMapper;
  private final CardDataRepository cardDataRepository;

  public CardDataImportService(
      DSLContext dsl, JsonMapper jsonMapper, CardDataRepository cardDataRepository) {
    this.dsl = dsl;
    this.jsonMapper = jsonMapper;
    this.cardDataRepository = cardDataRepository;
  }

  @Transactional
  public void importCardData(CardDataJson data) {
    cardDataRepository.processSetAliases(data.setAliases());
    cardDataRepository.processAliases(data.cardAliases());

    // create lookup tables
    Map<String, Integer> cardTypeIds =
        cardDataRepository.upsertLookupEntity(
            extractCardTypes(data), CARD_TYPE, CARD_TYPE.NAME, CARD_TYPE.ID);
    Map<String, Integer> raceIds =
        cardDataRepository.upsertLookupEntity(extractRaces(data), RACE, RACE.NAME, RACE.ID);
    Map<String, Integer> illustratorIds =
        cardDataRepository.upsertLookupEntity(
            extractIllustrators(data), ILLUSTRATOR, ILLUSTRATOR.NAME, ILLUSTRATOR.ID);
    Map<String, Integer> productTypeIds =
        cardDataRepository.upsertLookupEntity(
            extractProductTypes(data), PRODUCT_TYPE, PRODUCT_TYPE.NAME, PRODUCT_TYPE.ID);
    Map<String, Integer> rarityIds = cardDataRepository.upsertRarities(data.rarities());

    // Set groups and card sets
    Map<String, Integer> setGroupIds = cardDataRepository.upsertSetGroups(data.setGroups());
    Map<String, Integer> setIds =
        cardDataRepository.upsertCardSets(data.cardSets(), setGroupIds, productTypeIds);

    // Cards
    Map<String, Integer> cardIds = cardDataRepository.upsertCards(data.cards());

    // Card sides
    Map<Long, Integer> cardSideIds =
        cardDataRepository.upsertCardSides(data.cards(), jsonMapper, cardIds);

    // Side junction tables
    cardDataRepository.replaceSideJunctions(
        data.cards(), cardIds, cardSideIds, cardTypeIds, raceIds);

    // card_civ_group
    cardDataRepository.syncCivGroups(data.cardCivGroups(), cardIds);

    // abilities
    Map<String, Integer> abilityIds = cardDataRepository.upsertAbilities(data.printings());

    // printings
    Map<String, Integer> printingIds =
        cardDataRepository.upsertPrintings(
            data.printings(), cardIds, setIds, rarityIds, illustratorIds);

    // printing_side + printing_side_ability
    cardDataRepository.syncPrintingSides(
        data.printings(), printingIds, cardIds, cardSideIds, abilityIds);

    cleanupOrphanedAbilities();

    log.info(
        "Import complete: {} cards, {} printings", data.cards().size(), data.printings().size());
  }

  private Set<String> extractCardTypes(CardDataJson data) {
    return data.cards().stream()
        .flatMap(c -> c.sides().stream())
        .flatMap(s -> s.cardTypes().stream())
        .collect(Collectors.toSet());
  }

  private Set<String> extractRaces(CardDataJson data) {
    return data.cards().stream()
        .flatMap(c -> c.sides().stream())
        .flatMap(s -> s.races().stream())
        .collect(Collectors.toSet());
  }

  private Set<String> extractProductTypes(CardDataJson data) {
    return data.cardSets().stream()
        .map(CardSetJson::productType)
        .filter(pt -> pt != null && !pt.isEmpty())
        .collect(Collectors.toSet());
  }

  private Set<String> extractIllustrators(CardDataJson data) {
    return data.printings().stream()
        .map(PrintingJson::illustrator)
        .filter(i -> i != null && !i.isEmpty())
        .collect(Collectors.toSet());
  }

  private void cleanupOrphanedAbilities() {
    int deleted =
        dsl.deleteFrom(ABILITY)
            .where(
                ABILITY.ID.notIn(
                    dsl.selectDistinct(PRINTING_SIDE_ABILITY.ABILITY_ID)
                        .from(PRINTING_SIDE_ABILITY)))
            .execute();
    if (deleted > 0) {
      log.info("Cleaned up {} orphaned abilities", deleted);
    }
  }
}
