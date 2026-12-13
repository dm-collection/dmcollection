package net.dmcollection.server.carddata;

import static org.jooq.impl.DSL.field;
import static org.jooq.impl.DSL.name;
import static org.jooq.impl.DSL.row;
import static org.jooq.impl.DSL.select;
import static org.jooq.impl.DSL.selectFrom;
import static org.jooq.impl.DSL.table;
import static org.jooq.impl.DSL.val;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import org.jooq.DSLContext;
import org.jooq.Field;
import org.jooq.JSONB;
import org.jooq.Merge;
import org.jooq.MergeNotMatchedStep;
import org.jooq.MergeOnConditionStep;
import org.jooq.Record;
import org.jooq.Table;
import org.jooq.UniqueKey;
import org.jooq.impl.DSL;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Makes a table match a staging table, generically: the primary key comes from jOOQ, the columns
 * from the database catalog. Generated columns are left out, so the database computes them.
 *
 * <p>A staging table is a temp table with the target's non-generated columns and no constraints.
 * Rows go in as JSON arrays through {@code jsonb_populate_recordset}, which ignores unknown fields
 * and converts JSON arrays to SQL arrays.
 */
@Component
class TableMerger {

  private static final String TARGET_ALIAS = "t";
  private static final String SOURCE_ALIAS = "s";

  /** A staging table for {@code target}, holding the target's {@code columns}. */
  record Stage(Table<?> target, Table<Record> table, List<Field<?>> columns) {

    /** The staging table's column for a column of the target, qualified with the staging table. */
    <T> Field<T> field(Field<T> targetField) {
      return DSL.field(
          table.getQualifiedName().append(targetField.getUnqualifiedName()),
          targetField.getDataType());
    }
  }

  private final DSLContext dsl;
  private final JsonMapper jsonMapper;
  private final Map<Table<?>, List<Field<?>>> columnCache = new ConcurrentHashMap<>();

  TableMerger(DSLContext dsl, JsonMapper jsonMapper) {
    this.dsl = dsl;
    this.jsonMapper = jsonMapper;
  }

  /**
   * Creates an empty staging table for {@code target}, replacing one of the same name left from an
   * earlier import in the same transaction. It is dropped on commit.
   *
   * <p>The name is qualified with {@code pg_temp}, to avoid accidentally resolving to a permanent
   * table.
   */
  Stage createStage(Table<?> target) {
    List<Field<?>> columns = columns(target);
    Table<Record> stage = table(name("pg_temp", "stage_" + target.getName()));
    dsl.dropTableIfExists(stage).execute();
    dsl.createTemporaryTable(stage)
        .as(select(columns).from(target))
        .withNoData()
        .onCommitDrop()
        .execute();
    return new Stage(target, stage, columns);
  }

  /** Inserts the rows (a JSON array of objects keyed by column name) into the staging table. */
  void insert(Stage stage, JsonNode rows) {
    if (rows.isEmpty()) {
      return;
    }
    JSONB json = JSONB.jsonb(jsonMapper.writeValueAsString(rows));
    dsl.insertInto(stage.table())
        .select(
            selectFrom(table("jsonb_populate_recordset(null::{0}, {1})", stage.table(), val(json))))
        .execute();
  }

  /** Updates the rows of the target that differ from the stage and inserts the missing ones. */
  TableChanges upsert(Stage stage) {
    return upsert(stage.target(), stage);
  }

  private <R extends Record> TableChanges upsert(Table<R> target, Stage stage) {
    Table<R> t = target.as(TARGET_ALIAS);
    Set<String> keys = primaryKey(target).stream().map(Field::getName).collect(Collectors.toSet());
    List<Field<?>> columns = stage.columns().stream().<Field<?>>map(t::field).toList();
    List<Field<?>> values = columns.stream().filter(c -> !keys.contains(c.getName())).toList();

    MergeOnConditionStep<R> merge = mergeOnKey(t, stage);
    MergeNotMatchedStep<R> matched = merge;
    if (!values.isEmpty()) {
      Map<Field<?>, Field<?>> updates = new LinkedHashMap<>();
      values.forEach(c -> updates.put(c, source(c)));
      matched =
          merge
              .whenMatchedAnd(row(values).isDistinctFrom(row(sources(values))))
              .thenUpdate()
              .set(updates);
    }
    return execute(matched.whenNotMatchedByTarget().thenInsert(columns).values(sources(columns)));
  }

  /** Deletes the rows of the target that are missing from the stage. */
  TableChanges deleteMissing(Stage stage) {
    return execute(
        mergeOnKey(stage.target().as(TARGET_ALIAS), stage).whenNotMatchedBySource().thenDelete());
  }

  /** {@code MERGE INTO target AS t USING stage AS s ON (t.pk…) = (s.pk…)}. */
  private <R extends Record> MergeOnConditionStep<R> mergeOnKey(Table<R> t, Stage stage) {
    List<Field<?>> keys = primaryKey(stage.target()).stream().<Field<?>>map(t::field).toList();
    return dsl.mergeInto(t)
        .using(stage.table().as(SOURCE_ALIAS))
        .on(row(keys).eq(row(sources(keys))));
  }

  /** Runs the MERGE and counts its actions. jOOQ has no {@code RETURNING} for MERGE. */
  private TableChanges execute(Merge<?> merge) {
    int inserted = 0;
    int updated = 0;
    int deleted = 0;
    for (String action :
        dsl.resultQuery("{0} returning merge_action()", merge).fetch(0, String.class)) {
      switch (action) {
        case "INSERT" -> inserted++;
        case "UPDATE" -> updated++;
        case "DELETE" -> deleted++;
        default -> throw new IllegalStateException("Unexpected merge action " + action);
      }
    }
    return new TableChanges(inserted, updated, deleted);
  }

  /** The column of the aliased staging table that matches {@code column}. */
  private static <T> Field<T> source(Field<T> column) {
    return field(name(SOURCE_ALIAS, column.getName()), column.getDataType());
  }

  private static List<Field<?>> sources(List<Field<?>> columns) {
    return columns.stream().<Field<?>>map(TableMerger::source).toList();
  }

  /**
   * The non-generated columns of the table, in table order. Their names come from the catalog,
   * their types from jOOQ.
   */
  private List<Field<?>> columns(Table<?> target) {
    return columnCache.computeIfAbsent(
        target,
        t -> {
          List<String> names =
              dsl.select(field(name("column_name"), String.class))
                  .from(table(name("information_schema", "columns")))
                  .where(field(name("table_schema"), String.class).eq(t.getSchema().getName()))
                  .and(field(name("table_name"), String.class).eq(t.getName()))
                  .and(field(name("is_generated"), String.class).eq("NEVER"))
                  .orderBy(field(name("ordinal_position")))
                  .fetch(0, String.class);
          if (names.isEmpty()) {
            throw new IllegalStateException("No columns found for table " + t.getQualifiedName());
          }
          return names.stream().<Field<?>>map(n -> jooqField(t, n)).toList();
        });
  }

  private static Field<?> jooqField(Table<?> table, String column) {
    Field<?> field = table.field(column);
    if (field == null) {
      throw new IllegalStateException(
          "Column "
              + column
              + " of "
              + table.getQualifiedName()
              + " is missing from the jOOQ classes: regenerate them");
    }
    return field;
  }

  private static List<? extends Field<?>> primaryKey(Table<?> target) {
    UniqueKey<?> pk = target.getPrimaryKey();
    if (pk == null) {
      throw new IllegalStateException("Table " + target.getName() + " has no primary key");
    }
    return pk.getFields();
  }
}
