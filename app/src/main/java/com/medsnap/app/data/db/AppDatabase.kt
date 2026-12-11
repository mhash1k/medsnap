package com.medsnap.app.data.db

import androidx.room.Database
import androidx.room.RoomDatabase
import com.medsnap.app.data.db.dao.AliasDao
import com.medsnap.app.data.db.dao.AppMetaDao
import com.medsnap.app.data.db.dao.BillDao
import com.medsnap.app.data.db.dao.BillLineDao
import com.medsnap.app.data.db.dao.MedicineDao
import com.medsnap.app.data.db.dao.ScanDao
import com.medsnap.app.data.db.dao.StockMovementDao
import com.medsnap.app.data.db.dao.TrainingSampleDao
import com.medsnap.app.data.db.dao.UserDao
import com.medsnap.app.data.db.entities.AppMetaEntity
import com.medsnap.app.data.db.entities.BillEntity
import com.medsnap.app.data.db.entities.BillLineEntity
import com.medsnap.app.data.db.entities.MedicineAliasEntity
import com.medsnap.app.data.db.entities.MedicineEntity
import com.medsnap.app.data.db.entities.ScanEntity
import com.medsnap.app.data.db.entities.StockMovementEntity
import com.medsnap.app.data.db.entities.TrainingSampleEntity
import com.medsnap.app.data.db.entities.UserEntity

@Database(
    entities = [
        MedicineEntity::class, MedicineAliasEntity::class, BillEntity::class, BillLineEntity::class,
        ScanEntity::class, TrainingSampleEntity::class, StockMovementEntity::class, UserEntity::class,
        AppMetaEntity::class,
    ],
    version = 2,
    exportSchema = false,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun medicineDao(): MedicineDao
    abstract fun aliasDao(): AliasDao
    abstract fun billDao(): BillDao
    abstract fun billLineDao(): BillLineDao
    abstract fun scanDao(): ScanDao
    abstract fun trainingSampleDao(): TrainingSampleDao
    abstract fun stockMovementDao(): StockMovementDao
    abstract fun userDao(): UserDao
    abstract fun appMetaDao(): AppMetaDao

    companion object {
        const val NAME = "medsnap.db"

        /** 2: bill_line.detected_by (how a photo line was found). */
        val MIGRATION_1_2 = object : androidx.room.migration.Migration(1, 2) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE bill_line ADD COLUMN detected_by TEXT")
            }
        }
    }
}
