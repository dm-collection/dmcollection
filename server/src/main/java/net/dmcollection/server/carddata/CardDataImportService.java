package net.dmcollection.server.carddata;

import java.nio.file.Path;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Imports the card-data v3 dataset ({@code card-data.json}) into the {@code card_data} schema.
 *
 * <p>Placeholder: the v2 importer was removed together with the schema change to {@code
 * card_data}. The generic v3 importer (staging tables + {@code MERGE}, redirects) replaces this
 * stub; until then nothing is imported.
 */
@Service
public class CardDataImportService {

  private static final Logger log = LoggerFactory.getLogger(CardDataImportService.class);

  public void importCardData(Path cardDataFile) {
    log.warn("The card-data v3 import is not implemented yet, skipping {}", cardDataFile);
  }
}
