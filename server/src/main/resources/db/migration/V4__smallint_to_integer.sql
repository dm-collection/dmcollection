-- Replace all smallint columns with integer (identity sequences follow the column type).

-- Lookup tables
ALTER TABLE card_type       ALTER COLUMN id TYPE integer;
ALTER TABLE race            ALTER COLUMN id TYPE integer;
ALTER TABLE soul            ALTER COLUMN id TYPE integer;
ALTER TABLE keyword_ability ALTER COLUMN id TYPE integer;
ALTER TABLE rarity          ALTER COLUMN id TYPE integer,
                            ALTER COLUMN sort_order TYPE integer;
ALTER TABLE treatment       ALTER COLUMN id TYPE integer;
ALTER TABLE product_type    ALTER COLUMN id TYPE integer;

-- Foreign keys and other columns
ALTER TABLE card_set             ALTER COLUMN product_type_id TYPE integer;
ALTER TABLE card_keyword_ability ALTER COLUMN keyword_ability_id TYPE integer;
ALTER TABLE card_side_card_type  ALTER COLUMN card_type_id TYPE integer,
                                 ALTER COLUMN position TYPE integer;
ALTER TABLE card_side_race       ALTER COLUMN race_id TYPE integer,
                                 ALTER COLUMN position TYPE integer;
ALTER TABLE card_side_soul       ALTER COLUMN soul_id TYPE integer,
                                 ALTER COLUMN position TYPE integer;
ALTER TABLE printing             ALTER COLUMN rarity_id TYPE integer,
                                 ALTER COLUMN treatment_id TYPE integer;
ALTER TABLE printing_side_ability ALTER COLUMN position TYPE integer,
                                  ALTER COLUMN indent_level TYPE integer;

-- Array defaults are re-set, otherwise they keep their '{}'::smallint[] cast
ALTER TABLE card      ALTER COLUMN sort_power_modifier TYPE integer,
                      ALTER COLUMN sort_civilization TYPE integer[],
                      ALTER COLUMN sort_civilization SET DEFAULT '{}';
ALTER TABLE card_side ALTER COLUMN side_order TYPE integer,
                      ALTER COLUMN civilization_ids TYPE integer[],
                      ALTER COLUMN civilization_ids SET DEFAULT '{}';

-- civ_count is generated from civilization_ids, which blocks changing the latter's type:
-- drop it and re-create it afterwards.
DROP INDEX idx_card_civ_group_civ_count;
ALTER TABLE card_civ_group DROP COLUMN civ_count;
ALTER TABLE card_civ_group ALTER COLUMN civilization_ids TYPE integer[],
                           ALTER COLUMN civilization_ids SET DEFAULT '{}';
ALTER TABLE card_civ_group
    ADD COLUMN civ_count integer NOT NULL GENERATED ALWAYS AS (cardinality(civilization_ids)) STORED;
CREATE INDEX idx_card_civ_group_civ_count ON card_civ_group (civ_count);
