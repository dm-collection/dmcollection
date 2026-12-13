-- =============================================================================
-- card-data v3: the imported tables move into their own schema `card_data`.
-- =============================================================================
-- Rules for the card_data schema:
--   * A table holds only columns of the published dataset, plus generated columns.
--     App-owned data lives in `public` (e.g. card_search).
--   * Ids come from the dataset (no identity columns).
--   * FK and UNIQUE constraints are DEFERRABLE, so the import can run
--     SET CONSTRAINTS ALL DEFERRED and merge the tables in any order.
--   * FKs from user tables to card/printing are non-deferrable with ON UPDATE CASCADE:
--     ids can be remapped once (legacy id adoption), but deleting a referenced
--     card/printing fails at once.
-- =============================================================================

CREATE SCHEMA card_data;

ALTER TABLE card_type             SET SCHEMA card_data;
ALTER TABLE race                  SET SCHEMA card_data;
ALTER TABLE soul                  SET SCHEMA card_data;
ALTER TABLE illustrator           SET SCHEMA card_data;
ALTER TABLE product_type          SET SCHEMA card_data;
ALTER TABLE rarity                SET SCHEMA card_data;
ALTER TABLE set_group             SET SCHEMA card_data;
ALTER TABLE card_set              SET SCHEMA card_data;
ALTER TABLE card                  SET SCHEMA card_data;
ALTER TABLE card_side             SET SCHEMA card_data;
ALTER TABLE card_side_card_type   SET SCHEMA card_data;
ALTER TABLE card_side_race        SET SCHEMA card_data;
ALTER TABLE card_side_soul        SET SCHEMA card_data;
ALTER TABLE card_civ_group        SET SCHEMA card_data;
ALTER TABLE ability               SET SCHEMA card_data;
ALTER TABLE printing              SET SCHEMA card_data;
ALTER TABLE printing_side         SET SCHEMA card_data;
ALTER TABLE printing_side_ability SET SCHEMA card_data;

-- ---------------------------------------------------------------------------
-- App-derived search columns move out of card
-- ---------------------------------------------------------------------------

CREATE TABLE card_search (
    card_id         integer     PRIMARY KEY
                                REFERENCES card_data.card (id) ON DELETE CASCADE ON UPDATE CASCADE,
    search_name     text        NOT NULL,
    search_reading  text        NOT NULL
);

INSERT INTO card_search (card_id, search_name, search_reading)
SELECT id, search_name, search_reading FROM card_data.card;

ALTER TABLE card_data.card DROP COLUMN search_name,
                           DROP COLUMN search_reading;

-- ---------------------------------------------------------------------------
-- Unused columns
-- ---------------------------------------------------------------------------

ALTER TABLE card_data.card      DROP COLUMN language;
ALTER TABLE card_data.card_side DROP COLUMN side_type;
ALTER TABLE card_data.printing  DROP COLUMN treatment_id;

-- ---------------------------------------------------------------------------
-- Rarity: NONE is no longer a row, descriptions are app text
-- ---------------------------------------------------------------------------

UPDATE card_data.printing
SET rarity_id = NULL
WHERE rarity_id IN (SELECT id FROM card_data.rarity WHERE name = 'NONE');

DELETE FROM card_data.rarity WHERE name = 'NONE';

ALTER TABLE card_data.rarity DROP COLUMN description;

-- ---------------------------------------------------------------------------
-- Printing identity: public dm_id, separate takaratomy_id
-- ---------------------------------------------------------------------------

ALTER TABLE card_data.printing RENAME COLUMN official_site_id TO dm_id;
ALTER TABLE card_data.printing ALTER COLUMN dm_id SET NOT NULL;
ALTER TABLE card_data.printing RENAME CONSTRAINT printing_official_site_id_key TO printing_dm_id_key;

ALTER TABLE card_data.printing ADD COLUMN takaratomy_id text;
UPDATE card_data.printing SET takaratomy_id = dm_id;
ALTER TABLE card_data.printing ADD CONSTRAINT printing_takaratomy_id_key UNIQUE (takaratomy_id);

-- ---------------------------------------------------------------------------
-- Ids come from the dataset
-- ---------------------------------------------------------------------------

ALTER TABLE card_data.card_type      ALTER COLUMN id DROP IDENTITY;
ALTER TABLE card_data.race           ALTER COLUMN id DROP IDENTITY;
ALTER TABLE card_data.soul           ALTER COLUMN id DROP IDENTITY;
ALTER TABLE card_data.illustrator    ALTER COLUMN id DROP IDENTITY;
ALTER TABLE card_data.product_type   ALTER COLUMN id DROP IDENTITY;
ALTER TABLE card_data.rarity         ALTER COLUMN id DROP IDENTITY;
ALTER TABLE card_data.set_group      ALTER COLUMN id DROP IDENTITY;
ALTER TABLE card_data.card_set       ALTER COLUMN id DROP IDENTITY;
ALTER TABLE card_data.card           ALTER COLUMN id DROP IDENTITY;
ALTER TABLE card_data.card_side      ALTER COLUMN id DROP IDENTITY;
ALTER TABLE card_data.card_civ_group ALTER COLUMN id DROP IDENTITY;
ALTER TABLE card_data.ability        ALTER COLUMN id DROP IDENTITY;
ALTER TABLE card_data.printing       ALTER COLUMN id DROP IDENTITY;
ALTER TABLE card_data.printing_side  ALTER COLUMN id DROP IDENTITY;

-- ---------------------------------------------------------------------------
-- Deferrable FK and UNIQUE constraints inside card_data
-- ---------------------------------------------------------------------------
-- PostgreSQL checks non-deferrable UNIQUE constraints row by row, so a MERGE that
-- shifts values (rarity.sort_order + 1, swapped positions) would fail half way.
-- Primary keys stay non-deferrable: FKs need them, and the import never changes them.
-- No FK references a UNIQUE constraint (all reference id), so they can be re-created.

DO $$
DECLARE
    c record;
BEGIN
    FOR c IN
        SELECT con.conname, cls.relname, con.contype, pg_get_constraintdef(con.oid) AS def
        FROM pg_constraint con
        JOIN pg_class cls ON cls.oid = con.conrelid
        JOIN pg_namespace ns ON ns.oid = con.connamespace
        WHERE ns.nspname = 'card_data'
          AND con.contype IN ('f', 'u')
        ORDER BY cls.relname, con.conname
    LOOP
        IF c.contype = 'f' THEN
            EXECUTE format('ALTER TABLE card_data.%I ALTER CONSTRAINT %I DEFERRABLE INITIALLY IMMEDIATE',
                           c.relname, c.conname);
        ELSE
            EXECUTE format('ALTER TABLE card_data.%I DROP CONSTRAINT %I, ADD CONSTRAINT %I %s DEFERRABLE INITIALLY IMMEDIATE',
                           c.relname, c.conname, c.conname, c.def);
        END IF;
    END LOOP;
END
$$;

-- ---------------------------------------------------------------------------
-- FKs from user tables to card/printing: ON UPDATE CASCADE, deletes fail
-- ---------------------------------------------------------------------------

ALTER TABLE collection_entry
    DROP CONSTRAINT collection_entry_printing_id_fkey,
    ADD CONSTRAINT collection_entry_printing_id_fkey
        FOREIGN KEY (printing_id) REFERENCES card_data.printing (id) ON UPDATE CASCADE;

ALTER TABLE collection_history_entry
    DROP CONSTRAINT collection_history_entry_printing_id_fkey,
    ADD CONSTRAINT collection_history_entry_printing_id_fkey
        FOREIGN KEY (printing_id) REFERENCES card_data.printing (id) ON UPDATE CASCADE;

ALTER TABLE deck_version_entry
    DROP CONSTRAINT deck_version_entry_card_id_fkey,
    DROP CONSTRAINT deck_version_entry_printing_id_fkey,
    ADD CONSTRAINT deck_version_entry_card_id_fkey
        FOREIGN KEY (card_id) REFERENCES card_data.card (id) ON UPDATE CASCADE,
    ADD CONSTRAINT deck_version_entry_printing_id_fkey
        FOREIGN KEY (printing_id) REFERENCES card_data.printing (id) ON UPDATE CASCADE;

ALTER TABLE wishlist_entry
    DROP CONSTRAINT wishlist_entry_card_id_fkey,
    DROP CONSTRAINT wishlist_entry_printing_id_fkey,
    ADD CONSTRAINT wishlist_entry_card_id_fkey
        FOREIGN KEY (card_id) REFERENCES card_data.card (id) ON UPDATE CASCADE,
    ADD CONSTRAINT wishlist_entry_printing_id_fkey
        FOREIGN KEY (printing_id) REFERENCES card_data.printing (id) ON UPDATE CASCADE;

-- Private tags are user data: they no longer vanish silently with their card/printing.
ALTER TABLE card_private_tag
    DROP CONSTRAINT card_private_tag_card_id_fkey,
    ADD CONSTRAINT card_private_tag_card_id_fkey
        FOREIGN KEY (card_id) REFERENCES card_data.card (id) ON UPDATE CASCADE;

ALTER TABLE printing_private_tag
    DROP CONSTRAINT printing_private_tag_printing_id_fkey,
    ADD CONSTRAINT printing_private_tag_printing_id_fkey
        FOREIGN KEY (printing_id) REFERENCES card_data.printing (id) ON UPDATE CASCADE;

-- App-curated (currently unused): keep following their card on delete.
ALTER TABLE card_keyword_ability
    DROP CONSTRAINT card_keyword_ability_card_id_fkey,
    ADD CONSTRAINT card_keyword_ability_card_id_fkey
        FOREIGN KEY (card_id) REFERENCES card_data.card (id) ON DELETE CASCADE ON UPDATE CASCADE;

ALTER TABLE card_public_tag
    DROP CONSTRAINT card_public_tag_card_id_fkey,
    ADD CONSTRAINT card_public_tag_card_id_fkey
        FOREIGN KEY (card_id) REFERENCES card_data.card (id) ON DELETE CASCADE ON UPDATE CASCADE;

-- ---------------------------------------------------------------------------
-- Import bookkeeping
-- ---------------------------------------------------------------------------

CREATE TABLE card_data_import (
    id              integer     GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    data_version    text        NOT NULL,
    sha256          text        NOT NULL,
    imported_at     timestamptz NOT NULL DEFAULT now()
);
