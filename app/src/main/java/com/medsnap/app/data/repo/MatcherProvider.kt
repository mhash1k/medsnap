package com.medsnap.app.data.repo

import com.medsnap.app.ai.match.MatchEntry
import com.medsnap.app.ai.match.MedicineMatcher
import com.medsnap.app.data.db.dao.AliasDao
import com.medsnap.app.data.db.dao.MedicineDao
import com.medsnap.app.data.db.entities.MedicineEntity
import com.medsnap.app.di.AppScope
import com.medsnap.app.domain.model.MedicineInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/** Keeps an in-memory fuzzy index of every medicine and alias, rebuilt whenever the tables change. */
@Singleton
class MatcherProvider @Inject constructor(
    medicineDao: MedicineDao,
    aliasDao: AliasDao,
    @AppScope scope: CoroutineScope,
) {
    /**
     * [matcher] knows every medicine (voice, search). [photoMatcher] knows only medicines in stock, so a photo
     * cannot add a look-alike the shop does not have; it is the full matcher while nothing is stocked yet.
     */
    data class Snapshot(
        val matcher: MedicineMatcher,
        val medicines: Map<Long, MedicineEntity>,
        val photoMatcher: MedicineMatcher = matcher,
        val inStock: Set<Long>? = null,
    ) {
        /** Whether a photo may add this medicine. */
        fun photoAllows(id: Long): Boolean = inStock == null || id in inStock
    }

    private val _snapshot = MutableStateFlow<Snapshot?>(null)
    val snapshot: StateFlow<Snapshot?> = _snapshot

    init {
        scope.launch {
            combine(medicineDao.observeAll(), aliasDao.observeAll()) { meds, aliases ->
                val byMed = aliases.groupBy { it.medicineId }
                val entries = meds.map { m ->
                    MatchEntry(
                        id = m.id, brand = m.brand, strength = m.strength, generic = m.generic, company = m.company,
                        kind = m.kind, banglaName = m.banglaName, aliases = byMed[m.id].orEmpty().map { it.alias }, form = m.form,
                    )
                }
                val stocked = meds.filter { it.stockQty > 0 }.map { it.id }.toSet()
                val full = MedicineMatcher(entries)
                if (stocked.isEmpty()) Snapshot(full, meds.associateBy { it.id })
                else Snapshot(full, meds.associateBy { it.id }, MedicineMatcher(entries.filter { it.id in stocked }), stocked)
            }.collect { _snapshot.value = it }
        }
    }

    suspend fun current(): Snapshot = snapshot.filterNotNull().first()

    fun infoOf(id: Long): MedicineInfo? = _snapshot.value?.medicines?.get(id)?.toInfo()

    fun medicine(id: Long): MedicineEntity? = _snapshot.value?.medicines?.get(id)
}
