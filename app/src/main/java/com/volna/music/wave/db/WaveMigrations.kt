package com.volna.music.wave.db

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/** Миграции базы волны. Таблицы профиля меняются только через ALTER (профиль нельзя молча стирать). */
object WaveMigrations {
    /** 1 → 2: счётчик событий в ячейке аффинити (затухание по событиям) и граф радио (item-item). */
    val V1_V2 = object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `affinity` ADD COLUMN `evStamp` INTEGER NOT NULL DEFAULT -1")
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `radio_edge` (`seedId` TEXT NOT NULL, `neighborId` TEXT NOT NULL, " +
                    "`rank` INTEGER NOT NULL, `fetchedAt` INTEGER NOT NULL, PRIMARY KEY(`seedId`, `neighborId`))",
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_radio_edge_seedId` ON `radio_edge` (`seedId`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_radio_edge_fetchedAt` ON `radio_edge` (`fetchedAt`)")
        }
    }

    val ALL: Array<Migration> = arrayOf(V1_V2)
}
