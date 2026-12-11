package com.volna.music.wave.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

/**
 * Своя база модуля wave. Схемы экспортируются в app/schemas (exportSchema = true).
 *
 * Миграции: версия 1 — исходная. При изменении схемы добавляйте `Migration(n, n+1)` в [WaveMigrations.ALL];
 * автоматической деструктивной миграции при повышении версии НЕТ намеренно — профиль вкуса пользователя
 * нельзя молча стирать. Кэш (track/track_tag/candidate/mood_category) безопасно пересоздаётся
 * в миграции (`DROP`+`CREATE`), а таблицы профиля (affinity/artist/track_stat/ban/play_event) — только `ALTER`.
 * Понижение версии (откат приложения) разрешено деструктивно.
 */
@Database(
    entities = [
        TrackEntity::class, TrackTagEntity::class, ArtistEntity::class, TrackStatEntity::class, PlayEventEntity::class,
        AffinityEntity::class, BanEntity::class, QueueItemEntity::class, WaveSessionEntity::class,
        CandidateEntity::class, MoodCategoryEntity::class, KvEntity::class, RadioEdgeEntity::class,
    ],
    version = 2,
    exportSchema = true,
)
abstract class WaveDatabase : RoomDatabase() {
    abstract fun dao(): WaveDao

    companion object {
        const val NAME = "wave.db"

        fun build(context: Context): WaveDatabase =
            Room.databaseBuilder(context, WaveDatabase::class.java, NAME)
                .addMigrations(*WaveMigrations.ALL)
                .fallbackToDestructiveMigrationOnDowngrade(dropAllTables = true)
                .build()
    }
}
