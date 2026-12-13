package net.dmcollection.server.carddata;

import java.nio.file.Path;
import net.dmcollection.server.card.internal.RarityService;
import net.dmcollection.server.card.internal.query.CardTypeResolver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Profile;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

@Component
@Profile("!test")
public class CardDataStartupListener {

  private static final Logger log = LoggerFactory.getLogger(CardDataStartupListener.class);

  private final CardDataImportService importService;
  private final String cardDataPath;
  private final CardTypeResolver cardTypeResolver;
  private final RarityService rarityService;

  public CardDataStartupListener(
      CardDataImportService importService,
      @Value("${dmcollection.card-data-path:}") String cardDataPath,
      CardTypeResolver cardTypeResolver,
      RarityService rarityService) {
    this.importService = importService;
    this.cardDataPath = cardDataPath;
    this.cardTypeResolver = cardTypeResolver;
    this.rarityService = rarityService;
  }

  @EventListener(ApplicationReadyEvent.class)
  public void onApplicationReady() {
    if (cardDataPath == null || cardDataPath.isBlank()) {
      log.info("No card-data-path configured, skipping card data import");
    } else {
      log.info("Loading card data from {}", cardDataPath);
      try {
        importService.importCardData(Path.of(cardDataPath));
      } catch (RuntimeException e) {
        // The import ran in one transaction, so the previous card data is still intact.
        log.error(
            "Card data import from {} failed, continuing with the existing card data",
            cardDataPath,
            e);
      }
    }
    cardTypeResolver.loadNameToId();
    rarityService.loadRarities();
  }
}
