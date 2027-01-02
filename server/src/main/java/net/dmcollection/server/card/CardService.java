package net.dmcollection.server.card;

import static net.dmcollection.server.jooq.generated.card_data.tables.Ability.ABILITY;
import static net.dmcollection.server.jooq.generated.card_data.tables.Card.CARD;
import static net.dmcollection.server.jooq.generated.card_data.tables.CardSet.CARD_SET;
import static net.dmcollection.server.jooq.generated.card_data.tables.CardSide.CARD_SIDE;
import static net.dmcollection.server.jooq.generated.card_data.tables.CardSideCardType.CARD_SIDE_CARD_TYPE;
import static net.dmcollection.server.jooq.generated.card_data.tables.CardSideRace.CARD_SIDE_RACE;
import static net.dmcollection.server.jooq.generated.card_data.tables.CardType.CARD_TYPE;
import static net.dmcollection.server.jooq.generated.card_data.tables.Printing.PRINTING;
import static net.dmcollection.server.jooq.generated.card_data.tables.PrintingSide.PRINTING_SIDE;
import static net.dmcollection.server.jooq.generated.card_data.tables.PrintingSideAbility.PRINTING_SIDE_ABILITY;
import static net.dmcollection.server.jooq.generated.card_data.tables.Race.RACE;
import static net.dmcollection.server.jooq.generated.card_data.tables.Rarity.RARITY;
import static org.springframework.web.util.HtmlUtils.htmlEscape;

import com.fasterxml.jackson.annotation.JsonRawValue;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.jooq.DSLContext;
import org.jooq.JSONB;
import org.springframework.stereotype.Service;

@Service
public class CardService {

  private final DSLContext dsl;

  public CardService(DSLContext dsl) {
    this.dsl = dsl;
  }

  public record PrintingDto(
      Long id,
      String name,
      String dmId,
      String idText,
      String rarity,
      SetDto set,
      String zone,
      Set<String> civilizations,
      List<CardSideDto> sides) {}

  public record SetDto(Long id, String idText, String name) {}

  public record CardSideDto(
      Integer position,
      String name,
      String nameReading,
      @JsonRawValue String nameRuby, // JSON array of {text, ruby} segments
      String cost,
      List<String> civilizations,
      String power,
      String type,
      List<String> species,
      List<EffectDto> effects,
      String flavorText,
      String imageFile) {}

  public record EffectDto(String text, int position, List<ChildEffectDto> children) {}

  public record ChildEffectDto(String text, int position) {}

  private record AbilityRow(String text, int position, int indentLevel) {}

  public Optional<PrintingDto> getPrintingDto(String dmId) {
    // Phase 1: Main printing data
    var printingRecord =
        dsl.select(
                PRINTING.ID,
                PRINTING.DM_ID,
                PRINTING.COLLECTOR_NUMBER,
                CARD.NAME,
                CARD.DECK_ZONE,
                CARD_SET.ID,
                CARD_SET.CODE,
                CARD_SET.NAME,
                RARITY.NAME)
            .from(PRINTING)
            .join(CARD)
            .on(CARD.ID.eq(PRINTING.CARD_ID))
            .join(CARD_SET)
            .on(CARD_SET.ID.eq(PRINTING.SET_ID))
            .leftJoin(RARITY)
            .on(RARITY.ID.eq(PRINTING.RARITY_ID))
            .where(PRINTING.DM_ID.eq(dmId))
            .fetchOne();

    if (printingRecord == null) {
      return Optional.empty();
    }

    int printingId = printingRecord.get(PRINTING.ID);
    String officialSiteId = printingRecord.get(PRINTING.DM_ID);
    String collectorNumber = printingRecord.get(PRINTING.COLLECTOR_NUMBER);
    String rarityName = printingRecord.get(RARITY.NAME);
    String deckZone = printingRecord.get(CARD.DECK_ZONE);
    String cardName = printingRecord.get(CARD.NAME);
    SetDto setDto =
        new SetDto(
            printingRecord.get(CARD_SET.ID).longValue(),
            printingRecord.get(CARD_SET.CODE),
            printingRecord.get(CARD_SET.NAME));

    // Phase 2: Side data (card_side + printing_side)
    record SideRow(
        int cardSideId,
        int printingSideId,
        int sideOrder,
        String name,
        String nameReading,
        JSONB nameRuby,
        Integer cost,
        boolean costIsInfinity,
        Integer power,
        boolean powerIsInfinity,
        String powerModifier,
        List<Integer> civilizationIds,
        String flavorText,
        String imageFilename) {}

    List<SideRow> sideRows =
        dsl.select(
                CARD_SIDE.ID,
                PRINTING_SIDE.ID,
                CARD_SIDE.SIDE_ORDER,
                CARD_SIDE.NAME,
                CARD_SIDE.NAME_READING,
                CARD_SIDE.NAME_RUBY,
                CARD_SIDE.COST,
                CARD_SIDE.COST_IS_INFINITY,
                CARD_SIDE.POWER,
                CARD_SIDE.POWER_IS_INFINITY,
                CARD_SIDE.POWER_MODIFIER,
                CARD_SIDE.CIVILIZATION_IDS,
                PRINTING_SIDE.FLAVOR_TEXT,
                PRINTING_SIDE.IMAGE_FILENAME)
            .from(PRINTING_SIDE)
            .join(CARD_SIDE)
            .on(CARD_SIDE.ID.eq(PRINTING_SIDE.CARD_SIDE_ID))
            .where(PRINTING_SIDE.PRINTING_ID.eq(printingId))
            .orderBy(CARD_SIDE.SIDE_ORDER)
            .fetch(r ->
                new SideRow(
                    r.get(CARD_SIDE.ID),
                    r.get(PRINTING_SIDE.ID),
                    r.get(CARD_SIDE.SIDE_ORDER),
                    r.get(CARD_SIDE.NAME),
                    r.get(CARD_SIDE.NAME_READING),
                    r.get(CARD_SIDE.NAME_RUBY),
                    r.get(CARD_SIDE.COST),
                    r.get(CARD_SIDE.COST_IS_INFINITY),
                    r.get(CARD_SIDE.POWER),
                    r.get(CARD_SIDE.POWER_IS_INFINITY),
                    r.get(CARD_SIDE.POWER_MODIFIER),
                    Arrays.stream(r.get(CARD_SIDE.CIVILIZATION_IDS)).toList(),
                    r.get(PRINTING_SIDE.FLAVOR_TEXT),
                    r.get(PRINTING_SIDE.IMAGE_FILENAME)));

    if (sideRows.isEmpty()) {
      return Optional.of(
          new PrintingDto(
              (long) printingId,
              cardName,
              htmlEscape(officialSiteId, StandardCharsets.UTF_8.name()),
              null,
              rarityName,
              setDto,
              deckZone,
              Set.of(),
              null));
    }

    List<Integer> cardSideIds = sideRows.stream().map(SideRow::cardSideId).toList();
    List<Integer> printingSideIds = sideRows.stream().map(SideRow::printingSideId).toList();

    // Phase 3: Card types per side
    Map<Integer, List<String>> typesBySide = new LinkedHashMap<>();
    dsl.select(CARD_SIDE_CARD_TYPE.CARD_SIDE_ID, CARD_TYPE.NAME)
        .from(CARD_SIDE_CARD_TYPE)
        .join(CARD_TYPE)
        .on(CARD_TYPE.ID.eq(CARD_SIDE_CARD_TYPE.CARD_TYPE_ID))
        .where(CARD_SIDE_CARD_TYPE.CARD_SIDE_ID.in(cardSideIds))
        .orderBy(CARD_SIDE_CARD_TYPE.CARD_SIDE_ID, CARD_SIDE_CARD_TYPE.POSITION)
        .forEach(r ->
            typesBySide
                .computeIfAbsent(r.get(CARD_SIDE_CARD_TYPE.CARD_SIDE_ID), k -> new ArrayList<>())
                .add(r.get(CARD_TYPE.NAME)));

    // Phase 4: Races per side
    Map<Integer, List<String>> racesBySide = new LinkedHashMap<>();
    dsl.select(CARD_SIDE_RACE.CARD_SIDE_ID, RACE.NAME)
        .from(CARD_SIDE_RACE)
        .join(RACE)
        .on(RACE.ID.eq(CARD_SIDE_RACE.RACE_ID))
        .where(CARD_SIDE_RACE.CARD_SIDE_ID.in(cardSideIds))
        .orderBy(CARD_SIDE_RACE.CARD_SIDE_ID, CARD_SIDE_RACE.POSITION)
        .forEach(r ->
            racesBySide
                .computeIfAbsent(r.get(CARD_SIDE_RACE.CARD_SIDE_ID), k -> new ArrayList<>())
                .add(r.get(RACE.NAME)));

    // Phase 5: Abilities per printing side
    Map<Integer, List<AbilityRow>> abilitiesByPrintingSide = new LinkedHashMap<>();
    dsl.select(
            PRINTING_SIDE_ABILITY.PRINTING_SIDE_ID,
            ABILITY.TEXT,
            PRINTING_SIDE_ABILITY.POSITION,
            PRINTING_SIDE_ABILITY.INDENT_LEVEL)
        .from(PRINTING_SIDE_ABILITY)
        .join(ABILITY)
        .on(ABILITY.ID.eq(PRINTING_SIDE_ABILITY.ABILITY_ID))
        .where(PRINTING_SIDE_ABILITY.PRINTING_SIDE_ID.in(printingSideIds))
        .orderBy(PRINTING_SIDE_ABILITY.PRINTING_SIDE_ID, PRINTING_SIDE_ABILITY.POSITION)
        .forEach(r ->
            abilitiesByPrintingSide
                .computeIfAbsent(
                    r.get(PRINTING_SIDE_ABILITY.PRINTING_SIDE_ID), k -> new ArrayList<>())
                .add(
                    new AbilityRow(
                        r.get(ABILITY.TEXT),
                        r.get(PRINTING_SIDE_ABILITY.POSITION),
                        r.get(PRINTING_SIDE_ABILITY.INDENT_LEVEL))));

    // Assemble sides
    Set<String> allCivilizations = new java.util.LinkedHashSet<>();
    List<CardSideDto> sides = new ArrayList<>(sideRows.size());

    for (SideRow side : sideRows) {
      List<String> civNames = civilizationNames(side.civilizationIds());
      allCivilizations.addAll(civNames);

      String typeStr = null;
      List<String> types = typesBySide.get(side.cardSideId());
      if (types != null && !types.isEmpty()) {
        typeStr = htmlEscape(String.join("／", types), StandardCharsets.UTF_8.name());
      }

      List<String> races =
          racesBySide.getOrDefault(side.cardSideId(), List.of()).stream()
              .map(name -> htmlEscape(name, StandardCharsets.UTF_8.name()))
              .toList();

      List<EffectDto> effects =
          buildEffects(abilitiesByPrintingSide.getOrDefault(side.printingSideId(), List.of()));

      sides.add(
          new CardSideDto(
              side.sideOrder(),
              side.name(),
              side.nameReading(),
              side.nameRuby() != null ? side.nameRuby().data() : null,
              formatCost(side.cost(), side.costIsInfinity()),
              civNames,
              formatPower(side.power(), side.powerIsInfinity(), side.powerModifier()),
              typeStr,
              races,
              effects,
              side.flavorText(),
              side.imageFilename()));
    }

    return Optional.of(
        new PrintingDto(
            (long) printingId,
            cardName,
            htmlEscape(officialSiteId, StandardCharsets.UTF_8.name()),
            collectorNumber != null
                ? htmlEscape(collectorNumber, StandardCharsets.UTF_8.name())
                : null,
            rarityName,
            setDto,
            deckZone,
            allCivilizations,
            sides));
  }

  private static List<String> civilizationNames(List<Integer> civilizationIds) {
    if (civilizationIds == null || civilizationIds.isEmpty()) {
      return List.of(Civilization.ZERO.toString());
    }
    return civilizationIds.stream().map(id -> Civilization.values()[id].toString()).toList();
  }

  private static String formatCost(Integer cost, boolean isInfinity) {
    if (isInfinity) return "∞";
    if (cost == null) return null;
    return String.valueOf(cost);
  }

  private static String formatPower(Integer power, boolean isInfinity, String modifier) {
    if (isInfinity) return "∞";
    if (power == null) return null;
    return switch (modifier) {
      case "leading_plus" -> "+" + padZero(power);
      case "trailing_plus" -> padZero(power) + "+";
      case "trailing_minus" -> power + "-";
      default -> String.valueOf(power);
    };
  }

  private static String padZero(Integer power) {
    if (power == 0) {
      return "0000";
    }
    return power.toString();
  }

  private static List<EffectDto> buildEffects(List<AbilityRow> abilityRows) {
    if (abilityRows.isEmpty()) return List.of();

    List<EffectDto> effects = new ArrayList<>();
    String currentParentText = null;
    int currentParentPosition = 0;
    List<ChildEffectDto> currentChildren = null;

    for (AbilityRow row : abilityRows) {
      if (row.indentLevel() == 0) {
        // Flush previous parent
        if (currentParentText != null) {
          effects.add(new EffectDto(currentParentText, currentParentPosition, currentChildren));
        }
        currentParentText = row.text();
        currentParentPosition = row.position();
        currentChildren = new ArrayList<>();
      } else {
        // Child of current parent
        if (currentChildren != null) {
          currentChildren.add(new ChildEffectDto(row.text(), row.position()));
        }
      }
    }

    // Flush last parent
    if (currentParentText != null) {
      effects.add(new EffectDto(currentParentText, currentParentPosition, currentChildren));
    }

    return effects;
  }
}
