@file:OptIn(ExperimentalMaterial3Api::class)

package com.medsnap.app.ui.lowstock

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.medsnap.app.R
import com.medsnap.app.ui.components.MsTopBar
import com.medsnap.app.data.repo.MedicineRepository
import com.medsnap.app.ui.components.EmptyBlock
import com.medsnap.app.ui.components.NoticeCard
import com.medsnap.app.ui.components.MsCard
import com.medsnap.app.ui.components.groupItem
import com.medsnap.app.ui.components.num
import com.medsnap.app.ui.medicines.MedicineListRow
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

@HiltViewModel
class LowStockViewModel @Inject constructor(repo: MedicineRepository) : ViewModel() {
    val items = repo.observeLowStock().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
}

@Composable
fun LowStockScreen(onBack: () -> Unit, onStock: (Long) -> Unit, vm: LowStockViewModel = hiltViewModel()) {
    val items by vm.items.collectAsStateWithLifecycle()
    Scaffold(topBar = {
        MsTopBar(
            title = { Text(stringResource(R.string.low_stock)) },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) } },
        )
    }) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(18.dp)) {
            item {
                NoticeCard(
                    stringResource(R.string.n_need_attention, num(items.size)), stringResource(R.string.low_stock_hint),
                    Icons.Outlined.WarningAmber, warn = true, modifier = Modifier.padding(bottom = 13.dp),
                )
            }
            itemsIndexed(items, key = { _, m -> m.id }) { i, m ->
                MedicineListRow(m, onClick = { onStock(m.id) }, onStock = { onStock(m.id) }, modifier = Modifier.groupItem(i == 0, i == items.lastIndex), last = i == items.lastIndex)
            }
            if (items.isEmpty()) item { MsCard { EmptyBlock(stringResource(R.string.all_good), stringResource(R.string.no_low_stock), Icons.Outlined.CheckCircle) } }
        }
    }
}
