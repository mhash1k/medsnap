package com.medsnap.app.data.seed

import android.content.Context
import androidx.room.withTransaction
import com.medsnap.app.ai.count.ModelMeta
import com.medsnap.app.ai.group.StripLabels
import com.medsnap.app.data.db.AppDatabase
import com.medsnap.app.data.db.entities.AppMetaEntity
import com.medsnap.app.data.db.entities.MedicineEntity
import com.medsnap.app.data.repo.StockRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * One-time stock for testing the strip model: every medicine the bundled model was trained on gets
 * [TRAINED_STOCK] pieces, every other medicine 0. Photo scans only match medicines in stock, so a photo can
 * only add those. Runs once per [SETUP_VERSION]; sales and stock entries afterwards are kept.
 */
@Singleton
class TrainedStockSetup @Inject constructor(
    @ApplicationContext private val context: Context,
    private val db: AppDatabase,
    private val stock: StockRepository,
) {
    suspend fun runIfNeeded() {
        val meta = db.appMetaDao()
        if ((meta.get(KEY)?.toIntOrNull() ?: 0) >= SETUP_VERSION) return
        val model = runCatching {
            ModelMeta.parse(context.assets.open("models/model_meta.json").bufferedReader().use { it.readText() })
        }.getOrNull() ?: return
        val all = db.medicineDao().getAll()
        if (all.isEmpty()) return // seed not imported yet; try again next start
        val trained = trainedIds(model, all)
        db.withTransaction {
            for (m in all) {
                val want = if (m.id in trained) TRAINED_STOCK else 0L
                if (m.stockQty != want || m.needsStockEntry) stock.setCount(m.id, want, NOTE)
            }
            meta.put(AppMetaEntity(KEY, SETUP_VERSION.toString()))
        }
    }

    companion object {
        const val TRAINED_STOCK = 50L
        const val SETUP_VERSION = 1
        const val KEY = "trained_stock_setup"
        const val NOTE = "Test stock for trained medicines"

        /** DB ids of the medicines named by the model's strip labels. */
        fun trainedIds(model: ModelMeta, all: List<MedicineEntity>): Set<Long> =
            model.classNames.mapNotNull { label ->
                val want = model.medicines[label]?.let(StripLabels::parse) ?: StripLabels.BUILT_IN[label] ?: return@mapNotNull null
                all.firstOrNull {
                    it.brand.equals(want.brand, ignoreCase = true) &&
                        StripLabels.normStrength(it.strength) == StripLabels.normStrength(want.strength) &&
                        (want.form == null || it.form == want.form)
                }?.id
            }.toSet()
    }
}
