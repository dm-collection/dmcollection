package net.dmcollection.server.carddata;

/** Number of rows a merge inserted, updated and deleted in one table. */
public record TableChanges(int inserted, int updated, int deleted) {

  public TableChanges plus(TableChanges other) {
    return new TableChanges(
        inserted + other.inserted, updated + other.updated, deleted + other.deleted);
  }

  public boolean isEmpty() {
    return inserted == 0 && updated == 0 && deleted == 0;
  }
}
