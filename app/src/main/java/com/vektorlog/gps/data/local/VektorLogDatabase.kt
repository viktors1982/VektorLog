package com.vektorlog.gps.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters

@Database(
    entities = [
        TrackEntity::class,
        TrackPointEntity::class,
        WaypointEntity::class,
        SavedPlaceEntity::class,
        GeofenceEventEntity::class
    ],
    version = 1,
    exportSchema = true
)
@TypeConverters(Converters::class)
abstract class VektorLogDatabase : RoomDatabase() {

    abstract fun trackDao(): TrackDao
    abstract fun waypointDao(): WaypointDao
    abstract fun savedPlaceDao(): SavedPlaceDao

    companion object {
        const val DB_NAME = "vektorlog.db"

        @Volatile
        private var INSTANCE: VektorLogDatabase? = null

        fun getInstance(context: Context): VektorLogDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    VektorLogDatabase::class.java,
                    DB_NAME
                )
                    .setJournalMode(JournalMode.WRITE_AHEAD_LOGGING)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
