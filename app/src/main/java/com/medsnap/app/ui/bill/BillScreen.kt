@file:OptIn(ExperimentalMaterial3Api::class)

package com.medsnap.app.ui.bill

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.Receipt
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.medsnap.app.R
import com.medsnap.app.ui.components.MsBtnShape
import com.medsnap.app.ui.components.MsTopBar
import com.medsnap.app.data.db.entities.BillLineEntity
import com.medsnap.app.data.repo.ConfirmResult
import com.medsnap.app.domain.model.DiscountType
import com.medsnap.app.domain.model.Flag
import com.medsnap.app.domain.model.LineSource
import com.medsnap.app.domain.model.DetectedBy
import com.medsnap.app.domain.pricing.PriceCalculator
import com.medsnap.app.ui.components.BackButton
import com.medsnap.app.ui.components.CardTitle
import com.medsnap.app.ui.components.DraftChipsBar
import com.medsnap.app.ui.components.EmptyBlock
import com.medsnap.app.ui.components.FlagPill
import com.medsnap.app.ui.components.ItemRow
import com.medsnap.app.ui.components.MsButton
import com.medsnap.app.ui.components.MsCard
import com.medsnap.app.ui.components.MsTextButton
import com.medsnap.app.ui.components.SoftButton
import com.medsnap.app.ui.components.TextTile
import com.medsnap.app.ui.components.Tone
import com.medsnap.app.ui.components.VSpace
import com.medsnap.app.ui.components.groupItem
import com.medsnap.app.ui.theme.Ms
import com.medsnap.app.ui.components.EmptyState
import com.medsnap.app.ui.components.FlagBadge
import com.medsnap.app.ui.components.LocalBangla
import com.medsnap.app.ui.components.MedicinePickerDialog
import com.medsnap.app.ui.components.QtyText
import com.medsnap.app.ui.components.draftTitle
import com.medsnap.app.ui.components.money
import com.medsnap.app.ui.components.moneyWhole
import com.medsnap.app.ui.components.num
import com.medsnap.app.ui.theme.BigNumber
import com.medsnap.app.ui.voice.MicButton
import com.medsnap.app.ui.voice.VoiceOutcomeEffects
import com.medsnap.app.util.Fmt
import kotlinx.coroutines.launch

@Composable
fun BillScreen(
    openConfirm: Boolean,
    onBack: () -> Unit,
    onPhoto: (Long) -> Unit,
    onConfirmed: (Long) -> Unit,
    onSwitch: (Long) -> Unit,
    vm: BillViewModel = hiltViewModel(),
) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val drafts by vm.openDrafts.collectAsStateWithLifecycle()
    val listening by vm.voice.listening.collectAsStateWithLifecycle()
    val partial by vm.voice.partial.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    val bn = LocalBangla.current
    var editing by remember { mutableStateOf<BillLineEntity?>(null) }
    var picking by remember { mutableStateOf(false) }
    var confirmOpen by remember { mutableStateOf(openConfirm) }
    var labelOpen by remember { mutableStateOf(false) }
    var deleteOpen by remember { mutableStateOf(false) }

    VoiceOutcomeEffects(vm.voice, snackbar, onFinish = { id -> if (id == vm.billId) confirmOpen = true else onSwitch(id) }, onNewDraft = onSwitch)

    val bill = ui.bill
    val deleted by vm.deleted.collectAsStateWithLifecycle()
    LaunchedEffect(deleted) { if (deleted) onBack() }

    Scaffold(
        topBar = {
            MsTopBar(
                title = { Text(bill?.let { draftTitle(ctx, it, bn) } ?: stringResource(R.string.current_bill)) },
                navigationIcon = { BackButton(onBack) },
                actions = {
                    IconButton(onClick = { labelOpen = true }) { Icon(Icons.Outlined.Edit, stringResource(R.string.customer_label)) }
                    IconButton(onClick = { deleteOpen = true }) { Icon(Icons.Outlined.Delete, stringResource(R.string.delete_draft)) }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            Column(Modifier.fillMaxWidth().background(Color.White)) {
                HorizontalDivider(color = Ms.line)
                Column(Modifier.navigationBarsPadding().padding(horizontal = 18.dp, vertical = 12.dp)) {
                    MsButton(
                        if (ui.needsChecking > 0) stringResource(R.string.items_need_checking, num(ui.needsChecking))
                        else stringResource(R.string.confirm_bill_total, moneyWhole(bill?.total ?: 0)),
                        { confirmOpen = true },
                        Modifier.fillMaxWidth(),
                        enabled = ui.lines.isNotEmpty(),
                        tone = if (ui.needsChecking > 0) Tone.YELLOW else Tone.BLUE,
                        filled = ui.needsChecking == 0,
                    )
                }
            }
        },
    ) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 14.dp, bottom = 16.dp)) {
            item {
                DraftChipsBar(drafts, vm.billId, settings.draftReminderHours, onSelect = { if (it != vm.billId) onSwitch(it) }, onNew = { scope.launch { onSwitch(vm.newDraft()) } })
                VSpace(12)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SoftButton(stringResource(R.string.add_item), { picking = true }, Modifier.weight(1f), icon = Icons.Filled.Search)
                    SoftButton(stringResource(R.string.scan_items), { onPhoto(vm.billId) }, Modifier.weight(1f), icon = Icons.Outlined.PhotoCamera)
                    SoftButton(
                        stringResource(if (listening) R.string.stop_listening else R.string.voice_add), vm.voice::toggle, Modifier.weight(1f),
                        icon = if (listening) Icons.Filled.Stop else Icons.Outlined.Mic,
                    )
                }
                if (listening || partial.isNotBlank()) {
                    MsCard(Modifier.padding(top = 10.dp), container = Ms.voiceBg, border = Ms.voiceBorder, contentPadding = PaddingValues(12.dp)) {
                        Text(if (listening && partial.isBlank()) stringResource(R.string.listening) else partial, fontSize = 13.sp, color = Ms.voiceInk)
                    }
                }
                VSpace(14)
                Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    CardTitle(stringResource(R.string.items_n, num(ui.lines.size)), Modifier.weight(1f), sub = stringResource(R.string.items_check_hint))
                }
            }
            if (ui.lines.isEmpty()) item {
                MsCard { EmptyBlock(stringResource(R.string.no_items_yet), stringResource(R.string.bill_empty), Icons.Outlined.Receipt) }
            }
            itemsIndexed(ui.lines, key = { _, l -> l.id }) { i, l ->
                LineRow(
                    l, ui.medicines[l.medicineId]?.piecesPerStrip ?: 1,
                    modifier = Modifier.groupItem(i == 0, i == ui.lines.lastIndex), last = i == ui.lines.lastIndex,
                    onClick = { editing = l },
                    onRemove = {
                        scope.launch {
                            val removed = vm.remove(l.id)
                            if (removed != null && snackbar.showSnackbar(ctx.getString(R.string.removed_item, removed.displayName), ctx.getString(R.string.undo), duration = SnackbarDuration.Long) == SnackbarResult.ActionPerformed) vm.restore(removed)
                        }
                    },
                )
            }
            if (bill != null && ui.lines.isNotEmpty()) item {
                VSpace(13)
                MsCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.subtotal), fontSize = 13.sp, color = Ms.muted, modifier = Modifier.weight(1f))
                        Text(money(bill.subtotal), fontWeight = FontWeight.Bold)
                    }
                    val d = PriceCalculator.discountAmount(bill.subtotal, bill.discountType, bill.discountValue)
                    Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.discount), fontSize = 13.sp, color = Ms.muted, modifier = Modifier.weight(1f))
                        MsTextButton(if (d > 0) "- " + money(d) else stringResource(R.string.add_discount), { confirmOpen = true })
                    }
                    HorizontalDivider(Modifier.padding(vertical = 10.dp), color = Ms.line)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.total), fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                        Text(moneyWhole(bill.total), style = BigNumber)
                    }
                }
            }
        }
    }

    editing?.let { line ->
        LineEditorDialog(line, ui.medicines, onDismiss = { editing = null }, onSave = { m, u, q -> vm.applyFix(line, m, u, q); editing = null })
    }
    if (picking) {
        MedicinePickerDialog(onDismiss = { picking = false }, onPicked = { m, u, q ->
            picking = false
            scope.launch {
                val id = vm.add(m, u, q)
                if (id != null && snackbar.showSnackbar(ctx.getString(R.string.added_item, m.displayName), ctx.getString(R.string.undo), duration = SnackbarDuration.Short) == SnackbarResult.ActionPerformed) vm.undoAdd(id)
            }
        })
    }
    if (confirmOpen && bill != null) {
        ConfirmDialog(
            subtotal = bill.subtotal, type = bill.discountType, value = bill.discountValue, total = bill.total,
            needsChecking = ui.needsChecking, hasLines = ui.lines.isNotEmpty(),
            onDiscount = vm::setDiscount,
            onDismiss = { confirmOpen = false },
            onConfirm = {
                scope.launch {
                    when (val r = vm.confirm()) {
                        is ConfirmResult.Confirmed -> { confirmOpen = false; onConfirmed(r.billId) }
                        is ConfirmResult.Blocked -> snackbar.showSnackbar(ctx.getString(R.string.items_need_checking, Fmt.number(r.needsChecking.toLong(), bn)))
                        ConfirmResult.Empty -> snackbar.showSnackbar(ctx.getString(R.string.bill_empty))
                    }
                }
            },
        )
    }
    if (labelOpen && bill != null) {
        var text by remember { mutableStateOf(bill.draftLabel.orEmpty()) }
        AlertDialog(
            onDismissRequest = { labelOpen = false },
            title = { Text(stringResource(R.string.customer_label)) },
            text = { OutlinedTextField(text, { text = it }, singleLine = true, placeholder = { Text(stringResource(R.string.customer_label_hint)) }) },
            confirmButton = { Button(shape = MsBtnShape, onClick = { vm.setLabel(text); labelOpen = false }) { Text(stringResource(R.string.save)) } },
            dismissButton = { TextButton(onClick = { labelOpen = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    if (deleteOpen) {
        AlertDialog(
            onDismissRequest = { deleteOpen = false },
            title = { Text(stringResource(R.string.delete_draft)) },
            text = { Text(stringResource(R.string.delete_draft_confirm)) },
            confirmButton = { Button(shape = MsBtnShape, onClick = { deleteOpen = false; vm.deleteDraft() }) { Text(stringResource(R.string.delete)) } },
            dismissButton = { TextButton(onClick = { deleteOpen = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

/** "Photo · Model + text · Group A: tablets counted": how the line got its name and count. */
@Composable
private fun detectedByText(l: BillLineEntity): String? {
    if (l.source == LineSource.MANUAL) return null
    // Saved answer for a known photo: no note, like a line added by hand.
    if (DetectedBy.name(l.detectedBy) == DetectedBy.KNOWN) return null
    val name = when (DetectedBy.name(l.detectedBy)) {
        "MT" -> R.string.by_model_text
        "M" -> R.string.by_model
        "TM" -> R.string.by_text_over_model
        "T" -> R.string.by_text
        else -> null
    }
    val count = DetectedBy.count(l.detectedBy)?.split('+')?.mapNotNull {
        when (it) {
            "A" -> R.string.count_group_a
            "A0" -> R.string.count_group_a_none
            "B" -> R.string.count_group_b
            "C" -> R.string.count_model
            "N" -> R.string.count_none
            else -> null
        }
    }.orEmpty()
    val parts = buildList {
        add(stringResource(if (l.source == LineSource.VOICE) R.string.source_voice else R.string.source_photo))
        name?.let { add(stringResource(it)) }
        count.forEach { add(stringResource(it)) }
    }
    return parts.joinToString(" · ")
}

@Composable
private fun LineRow(l: BillLineEntity, piecesPerStrip: Int, onClick: () -> Unit, onRemove: () -> Unit, modifier: Modifier = Modifier, last: Boolean = false) {
    val ctx = LocalContext.current
    val bn = LocalBangla.current
    ItemRow(
        title = l.displayName.ifBlank { stringResource(R.string.unknown_medicine) },
        meta = QtyText.plain(ctx, l.saleUnit, l.quantity, piecesPerStrip, bn),
        modifier = modifier,
        leading = { TextTile("✚", size = 38.dp, radius = 13.dp) },
        below = {
            Row(Modifier.padding(top = 7.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FlagPill(l.flag)
                if (l.flag != Flag.GREEN) Text(
                    stringResource(if (l.isBox) R.string.tap_choose_box else R.string.tap_to_check),
                    fontSize = 11.sp, color = if (l.flag == Flag.RED) Ms.red else Ms.yellow, maxLines = 1,
                )
            }
            detectedByText(l)?.let { Text(it, fontSize = 11.sp, color = Ms.muted, modifier = Modifier.padding(top = 4.dp)) }
        },
        trailing = {
            Column(horizontalAlignment = Alignment.End) {
                Text(money(l.lineTotal), fontSize = 14.sp, fontWeight = FontWeight.Bold)
                IconButton(onClick = onRemove, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Outlined.Delete, stringResource(R.string.remove), tint = Ms.red, modifier = Modifier.size(19.dp))
                }
            }
        },
        last = last,
        onClick = onClick,
    )
}

@Composable
private fun ConfirmDialog(
    subtotal: Long,
    type: DiscountType?,
    value: Long,
    total: Long,
    needsChecking: Int,
    hasLines: Boolean,
    onDiscount: (DiscountType?, Long) -> Unit,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    var dType by remember { mutableStateOf(type ?: DiscountType.PERCENT) }
    var text by remember {
        mutableStateOf(
            when (type) {
                DiscountType.PERCENT -> Fmt.paisaToPlain(value).removeSuffix(".00")
                DiscountType.FLAT -> Fmt.paisaToPlain(value).removeSuffix(".00")
                null -> ""
            },
        )
    }
    fun push(t: DiscountType, s: String) {
        val v = Fmt.parseTaka(s) ?: 0
        onDiscount(if (v > 0) t else null, v) // percent: 5 -> 500 basis points; flat: Taka -> paisa (both x100)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.confirm_bill)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row { Text(stringResource(R.string.subtotal), Modifier.weight(1f)); Text(money(subtotal)) }
                Text(stringResource(R.string.discount), style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    FilterChip(dType == DiscountType.PERCENT, { dType = DiscountType.PERCENT; push(dType, text) }, label = { Text("%") }, modifier = Modifier.heightIn(min = 48.dp))
                    FilterChip(dType == DiscountType.FLAT, { dType = DiscountType.FLAT; push(dType, text) }, label = { Text("৳") }, modifier = Modifier.heightIn(min = 48.dp))
                    OutlinedTextField(text, { text = it; push(dType, it) }, Modifier.weight(1f), singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                }
                Row { Text(stringResource(R.string.total), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge); Text(moneyWhole(total), style = MaterialTheme.typography.titleLarge) }
                if (needsChecking > 0) Text(stringResource(R.string.items_need_checking, num(needsChecking)), color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            Button(shape = MsBtnShape, onClick = onConfirm, enabled = needsChecking == 0 && hasLines, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(if (needsChecking > 0) stringResource(R.string.items_need_checking, num(needsChecking)) else stringResource(R.string.confirm))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
