package net.dmcollection.server.carddata;

/** The card-data file can't be imported: it is malformed or breaks the dataset contract. */
public class CardDataImportException extends RuntimeException {

  public CardDataImportException(String message) {
    super(message);
  }

  public CardDataImportException(String message, Throwable cause) {
    super(message, cause);
  }
}
