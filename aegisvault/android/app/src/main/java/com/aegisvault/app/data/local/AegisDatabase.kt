package com.aegisvault.app.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Room database holding the offline metadata cache.
 *
 * Version history:
 *  - v1: items + folders
 *  - v2: added `cached_blobs`
 *  - v3: added the music layer — `artist`/`album`/`duration_ms`/`playlist_id`
 *        on items, plus the `vault_playlists` table
 *  - v4: duplicate detection (`content_sha256`) and the 30-day trash
 *  - v5: split-upload linkage — `part_index`/`total_parts`/`group_id` on items
 *  - v6: transfer history + restart-safe transfer intents
 *  - v7: authenticated payloads — `payload_format`/`plain_size_bytes`/
 *        `channel_id` on items; `tg_message_id` index drops its uniqueness
 *        (message ids repeat across channels)
 *
 * `exportSchema = true` writes the JSON schema into `app/schemas`, which is what
 * lets the migration tests and future diffs stay honest.
 */
@Database(
    entities = [
        VaultItemEntity::class,
        FolderEntity::class,
        CachedBlobEntity::class,
        PlaylistEntity::class,
        TransferHistoryEntity::class,
        TransferIntentEntity::class,
    ],
    version = 7,
    exportSchema = true,
)
abstract class AegisDatabase : RoomDatabase() {

    abstract fun vaultDao(): VaultDao

    companion object {
        private const val NAME = "aegisvault.db"

        /** v1 -> v2: added the offline blob cache table. */
        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `cached_blobs` (
                        `item_id` TEXT NOT NULL,
                        `path` TEXT NOT NULL,
                        `bytes` INTEGER NOT NULL,
                        `last_used_at` INTEGER NOT NULL,
                        PRIMARY KEY(`item_id`),
                        FOREIGN KEY(`item_id`) REFERENCES `vault_items`(`id`)
                            ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_cached_blobs_item_id ON cached_blobs(item_id)")
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_cached_blobs_last_used_at ON cached_blobs(last_used_at)",
                )
            }
        }

        /**
         * v2 -> v3: the music layer.
         *
         * SQLite's `ALTER TABLE ADD COLUMN` is the only structure-preserving way
         * to add columns, and Room requires the resulting schema to match the
         * entity exactly — including nullability and defaults — or it refuses at
         * runtime with an "identity hash mismatch".
         */
        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `vault_items` ADD COLUMN `artist` TEXT")
                db.execSQL("ALTER TABLE `vault_items` ADD COLUMN `album` TEXT")
                db.execSQL("ALTER TABLE `vault_items` ADD COLUMN `duration_ms` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `vault_items` ADD COLUMN `playlist_id` TEXT")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_vault_items_playlist_id ON vault_items(playlist_id)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `vault_playlists` (
                        `id` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `created_at` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent(),
                )
            }
        }

        /**
         * v3 -> v4: duplicate detection and the trash.
         *
         * Room compares the post-migration schema against the entity, so every
         * added column needs its exact type, nullability and default here. The
         * two indexes are not optional either: their absence fails the same
         * identity check at runtime with a message about a missing index.
         */
        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `vault_items` ADD COLUMN `content_sha256` TEXT")
                db.execSQL(
                    "ALTER TABLE `vault_items` ADD COLUMN `is_trashed` INTEGER NOT NULL DEFAULT 0",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_vault_items_content_sha256 " +
                        "ON vault_items(content_sha256)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_vault_items_is_trashed " +
                        "ON vault_items(is_trashed)",
                )
            }
        }

        /**
         * v4 -> v5: split-upload linkage for files too large for one Telegram
         * document. Nullable columns without defaults so existing rows read as
         * whole uploads; the group index backs the sibling lookup on download.
         */
        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `vault_items` ADD COLUMN `part_index` INTEGER")
                db.execSQL("ALTER TABLE `vault_items` ADD COLUMN `total_parts` INTEGER")
                db.execSQL("ALTER TABLE `vault_items` ADD COLUMN `group_id` TEXT")
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_vault_items_group_id ON vault_items(group_id)",
                )
            }
        }

        /** v5 -> v6: transfer history + restart-safe intents (new tables only). */
        private val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `transfer_history` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `direction` TEXT NOT NULL,
                        `stage` TEXT NOT NULL,
                        `display_name` TEXT NOT NULL,
                        `vault_item_id` TEXT,
                        `size_bytes` INTEGER NOT NULL,
                        `bytes_written` INTEGER NOT NULL,
                        `started_at` INTEGER NOT NULL,
                        `finished_at` INTEGER NOT NULL,
                        `error` TEXT
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `transfer_intents` (
                        `intent_key` TEXT NOT NULL,
                        `direction` TEXT NOT NULL,
                        `vault_item_id` TEXT,
                        `uri_string` TEXT,
                        `folder_id` TEXT,
                        `display_name` TEXT NOT NULL,
                        `size_bytes` INTEGER NOT NULL,
                        `resume_data` TEXT,
                        `enqueued_at` INTEGER NOT NULL,
                        PRIMARY KEY(`intent_key`)
                    )
                    """.trimIndent(),
                )
            }
        }

        /**
         * v6 -> v7: authenticated-payload columns (all nullable so legacy rows
         * read as CTR segments) and the tg_message_id index losing its
         * uniqueness — the same message id in two channels is two rows.
         */
        private val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `vault_items` ADD COLUMN `payload_format` TEXT")
                db.execSQL("ALTER TABLE `vault_items` ADD COLUMN `plain_size_bytes` INTEGER")
                db.execSQL("ALTER TABLE `vault_items` ADD COLUMN `channel_id` TEXT")
                db.execSQL("ALTER TABLE `vault_items` ADD COLUMN `total_plain_size_bytes` INTEGER")
                db.execSQL("DROP INDEX IF EXISTS index_vault_items_tg_message_id")
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_vault_items_tg_message_id " +
                        "ON vault_items(tg_message_id)",
                )
            }
        }

        fun build(context: Context): AegisDatabase =
            Room.databaseBuilder(context.applicationContext, AegisDatabase::class.java, NAME)
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7)
                .fallbackToDestructiveMigrationOnDowngrade()
                .build()
    }
}
