package com.medsnap.app.ui.voice

import android.Manifest
import android.content.pm.PackageManager
import android.speech.SpeechRecognizer
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.medsnap.app.R
import com.medsnap.app.ai.voice.SpeechEngine
import com.medsnap.app.ai.voice.SpeechEvent
import com.medsnap.app.ai.voice.Speaker
import com.medsnap.app.data.db.entities.MedicineEntity
import com.medsnap.app.data.prefs.SettingsStore
import com.medsnap.app.data.repo.BillRepository
import com.medsnap.app.data.repo.MatcherProvider
import com.medsnap.app.domain.model.MedicineKind
import com.medsnap.app.domain.pricing.PriceCalculator
import com.medsnap.app.domain.usecase.BillTarget
import com.medsnap.app.domain.usecase.DraftManager
import com.medsnap.app.domain.usecase.VoiceCommandRunner
import com.medsnap.app.domain.usecase.VoiceOutcome
import com.medsnap.app.ui.components.InfoDialog
import com.medsnap.app.ui.components.LocalBangla
import com.medsnap.app.ui.components.QtyText
import com.medsnap.app.data.db.entities.BillLineEntity
import com.medsnap.app.util.Fmt
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/** Shared by Home and Bill: listening state, outcomes, undo and spoken answers. */
class VoiceHelper(
    private val speech: SpeechEngine,
    private val runner: VoiceCommandRunner,
    private val bills: BillRepository,
    private val speaker: Speaker,
    private val settings: SettingsStore,
    private val matcher: MatcherProvider,
    private val drafts: DraftManager,
    private val scope: CoroutineScope,
) {
    private val _listening = MutableStateFlow(false)
    val listening: StateFlow<Boolean> = _listening
    private val _partial = MutableStateFlow("")
    val partial: StateFlow<String> = _partial
    private val _events = Channel<VoiceOutcome>(Channel.BUFFERED)
    val events = _events.receiveAsFlow()
    private var job: Job? = null

    fun toggle() {
        if (_listening.value) stop() else start()
    }

    private fun start() {
        job?.cancel()
        _partial.value = ""
        _listening.value = true
        job = scope.launch {
            try {
                speech.listen().collect { ev ->
                    when (ev) {
                        is SpeechEvent.Partial -> _partial.value = ev.text
                        is SpeechEvent.Results -> {
                            _listening.value = false
                            _partial.value = ev.alternatives.firstOrNull().orEmpty()
                            _events.send(runner.run(ev.alternatives))
                        }
                        is SpeechEvent.Error -> _events.send(VoiceOutcome.Failed(ev.code))
                        SpeechEvent.Ready, SpeechEvent.Speaking -> {}
                    }
                }
            } finally {
                _listening.value = false
            }
        }
    }

    fun stop() {
        job?.cancel()
        _listening.value = false
    }

    // ---- Home voice billing: one new bill per session, keeps listening for more medicines ----

    /** Items added in the running Home session, or null when no session is running. */
    private val _session = MutableStateFlow<VoiceSession?>(null)
    val session: StateFlow<VoiceSession?> = _session
    private var sessionBillId: Long? = null

    fun toggleBillSession() {
        if (_session.value != null) finishSession() else startSession()
    }

    /** Stops listening; if anything was added, opens that bill. */
    fun finishSession() {
        job?.cancel()
        sessionBillId?.let { id -> scope.launch { _events.send(VoiceOutcome.OpenBill(id)) } }
        endSession()
    }

    /** Stops a session without opening the bill (e.g. the user left Home). Items already added stay in their bill. */
    fun cancelSession() {
        if (_session.value == null) return
        job?.cancel()
        endSession()
    }

    private fun endSession() {
        _listening.value = false
        _session.value = null
        sessionBillId = null
    }

    private fun startSession() {
        job?.cancel()
        sessionBillId = null
        _session.value = VoiceSession(emptyList())
        // A Home session always starts a fresh bill (only once something is actually added).
        val target = object : BillTarget {
            override suspend fun forAdd(): Long = sessionBillId ?: drafts.newDraft().also { sessionBillId = it }
            override suspend fun existing(): Long? = sessionBillId
        }
        job = scope.launch {
            var waitingForMore = false
            while (true) {
                _partial.value = ""
                _listening.value = true
                val heard = listenOnce(if (waitingForMore) FOLLOW_UP_WINDOW_MS else null)
                _listening.value = false
                val bill = sessionBillId
                when (heard) {
                    is Utterance.Heard -> {
                        _partial.value = heard.alternatives.first()
                        val outcome = runner.run(heard.alternatives, target)
                        if (outcome is VoiceOutcome.Added) {
                            _session.value = VoiceSession(_session.value?.added.orEmpty() + outcome.lines)
                        } else {
                            _events.send(outcome)
                        }
                        val keepGoing = when (outcome) {
                            is VoiceOutcome.Added -> true
                            is VoiceOutcome.Finish, is VoiceOutcome.NewDraft -> false
                            else -> sessionBillId != null
                        }
                        if (!keepGoing) break
                        waitingForMore = sessionBillId != null
                    }
                    Utterance.Silence -> {
                        if (bill != null) _events.send(VoiceOutcome.OpenBill(bill))
                        else _events.send(VoiceOutcome.Failed(SpeechRecognizer.ERROR_SPEECH_TIMEOUT))
                        break
                    }
                    is Utterance.Failed -> {
                        if (bill != null) _events.send(VoiceOutcome.OpenBill(bill))
                        else _events.send(VoiceOutcome.Failed(heard.code))
                        break
                    }
                }
            }
            endSession()
        }
    }

    private sealed interface Utterance {
        data class Heard(val alternatives: List<String>) : Utterance
        data object Silence : Utterance
        data class Failed(val code: Int) : Utterance
    }

    /** Listens for one phrase. With [window], gives up if the user hasn't started talking by then. */
    private suspend fun listenOnce(window: Long?): Utterance = coroutineScope {
        val result = CompletableDeferred<Utterance>()
        var spoke = false
        val listen = launch {
            speech.listen().collect { ev ->
                when (ev) {
                    SpeechEvent.Speaking -> spoke = true
                    is SpeechEvent.Partial -> { spoke = true; _partial.value = ev.text }
                    is SpeechEvent.Results -> result.complete(if (ev.alternatives.isEmpty()) Utterance.Silence else Utterance.Heard(ev.alternatives))
                    is SpeechEvent.Error -> result.complete(if (ev.code in SILENCE_ERRORS) Utterance.Silence else Utterance.Failed(ev.code))
                    SpeechEvent.Ready -> {}
                }
            }
            result.complete(Utterance.Silence)
        }
        val timer = window?.let { w -> launch { delay(w); if (!spoke) result.complete(Utterance.Silence) } }
        val r = result.await()
        listen.cancel()
        timer?.cancel()
        r
    }

    fun undo(o: VoiceOutcome) {
        scope.launch {
            when (o) {
                is VoiceOutcome.Added -> o.lines.forEach { bills.removeLine(it.id) }
                is VoiceOutcome.Removed -> bills.restoreLine(o.line)
                is VoiceOutcome.Changed -> bills.restoreLine(o.before)
                else -> {}
            }
        }
    }

    fun speakIfEnabled(text: String) {
        scope.launch {
            val s = settings.current()
            if (s.speakAnswers) speaker.speak(text, s.isBangla)
        }
    }

    fun piecesPerStrip(id: Long?): Int = id?.let { matcher.medicine(it)?.piecesPerStrip } ?: 1

    companion object {
        /** After a medicine is added, how long to wait for the next one before opening the bill. */
        const val FOLLOW_UP_WINDOW_MS = 5_000L
        private val SILENCE_ERRORS = setOf(SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
    }
}

/** A running Home voice-billing session. */
data class VoiceSession(val added: List<BillLineEntity>)

@Singleton
class VoiceHelperFactory @Inject constructor(
    private val speech: SpeechEngine,
    private val runner: VoiceCommandRunner,
    private val bills: BillRepository,
    private val speaker: Speaker,
    private val settings: SettingsStore,
    private val matcher: MatcherProvider,
    private val drafts: DraftManager,
) {
    fun create(scope: CoroutineScope) = VoiceHelper(speech, runner, bills, speaker, settings, matcher, drafts, scope)
}

@Composable
fun MicButton(listening: Boolean, onToggle: () -> Unit, modifier: Modifier = Modifier, size: Int = 64) {
    val ctx = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted -> if (granted) onToggle() }
    FilledIconButton(
        onClick = {
            if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) onToggle()
            else launcher.launch(Manifest.permission.RECORD_AUDIO)
        },
        modifier = modifier.size(size.dp),
        colors = if (listening) IconButtonDefaults.filledIconButtonColors(containerColor = MaterialTheme.colorScheme.error) else IconButtonDefaults.filledIconButtonColors(),
    ) {
        Icon(if (listening) Icons.Filled.Stop else Icons.Filled.Mic, stringResource(if (listening) R.string.stop_listening else R.string.speak), Modifier.size((size / 2).dp))
    }
}

/** Shows a toast-like snackbar with Undo for adds/removes/changes and an answer card for questions. */
@Composable
fun VoiceOutcomeEffects(
    helper: VoiceHelper,
    snackbar: SnackbarHostState,
    onFinish: (Long) -> Unit,
    onNewDraft: (Long) -> Unit = {},
    onOpenBill: (Long) -> Unit = {},
) {
    val ctx = LocalContext.current
    val bn = LocalBangla.current
    var card by remember { mutableStateOf<Pair<String, List<String>>?>(null) }
    LaunchedEffect(helper) {
        // Each outcome runs in its own coroutine so a snackbar waiting for Undo never delays the next one.
        helper.events.collect { o -> launch {
            fun qty(unit: com.medsnap.app.domain.model.SaleUnit, q: Int, medId: Long?) = QtyText.plain(ctx, unit, q, helper.piecesPerStrip(medId), bn)
            when (o) {
                is VoiceOutcome.Added -> {
                    val text = ctx.getString(R.string.voice_added, o.lines.joinToString(", ") { "${it.displayName} × ${qty(it.saleUnit, it.quantity, it.medicineId)}" })
                    if (snackbar.showSnackbar(text, ctx.getString(R.string.undo), duration = SnackbarDuration.Long) == SnackbarResult.ActionPerformed) helper.undo(o)
                }
                is VoiceOutcome.Removed -> {
                    if (snackbar.showSnackbar(ctx.getString(R.string.removed_item, o.line.displayName), ctx.getString(R.string.undo), duration = SnackbarDuration.Long) == SnackbarResult.ActionPerformed) helper.undo(o)
                }
                is VoiceOutcome.Changed -> {
                    val t = ctx.getString(R.string.voice_changed, o.after.displayName, qty(o.after.saleUnit, o.after.quantity, o.after.medicineId))
                    if (snackbar.showSnackbar(t, ctx.getString(R.string.undo), duration = SnackbarDuration.Long) == SnackbarResult.ActionPerformed) helper.undo(o)
                }
                is VoiceOutcome.Stock -> {
                    val m = o.medicine
                    val line = ctx.getString(if (m.kind == MedicineKind.STRIP) R.string.stock_pcs else R.string.stock_units, Fmt.number(m.stockQty, bn))
                    card = m.displayName to listOf(line)
                    helper.speakIfEnabled("${m.displayName}, $line")
                }
                is VoiceOutcome.Price -> {
                    val lines = priceLines(ctx, o.medicine, bn)
                    card = o.medicine.displayName to lines
                    helper.speakIfEnabled("${o.medicine.displayName}, ${lines.joinToString(", ")}")
                }
                is VoiceOutcome.Finish -> onFinish(o.billId)
                is VoiceOutcome.OpenBill -> onOpenBill(o.billId)
                is VoiceOutcome.NewDraft -> {
                    onNewDraft(o.billId)
                    snackbar.showSnackbar(ctx.getString(R.string.voice_new_draft, Fmt.digits(o.billId.toString(), bn)))
                }
                is VoiceOutcome.NotInBill -> snackbar.showSnackbar(ctx.getString(R.string.voice_not_in_bill, o.name))
                is VoiceOutcome.NotUnderstood -> snackbar.showSnackbar(ctx.getString(R.string.voice_not_understood, o.text))
                is VoiceOutcome.Failed -> snackbar.showSnackbar(
                    ctx.getString(
                        when (o.errorCode) {
                            SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechEngine.ERROR_LANGUAGE_UNAVAILABLE -> R.string.voice_err_network
                            SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> R.string.voice_err_nomatch
                            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> R.string.voice_err_permission
                            SpeechRecognizer.ERROR_CLIENT -> R.string.voice_err_unavailable
                            else -> R.string.voice_err_generic
                        },
                    ) + " (" + ctx.getString(R.string.voice_err_code, o.errorCode) + ")",
                )
            }
        } }
    }
    card?.let { (title, lines) -> InfoDialog(title, lines) { card = null } }
}

fun priceLines(ctx: android.content.Context, m: MedicineEntity, bn: Boolean): List<String> {
    val info = m.toInfo()
    return if (m.kind == MedicineKind.STRIP) listOf(
        ctx.getString(R.string.price_per_piece, Fmt.taka(PriceCalculator.piecePrice(info), bn)),
        ctx.getString(R.string.price_per_strip, Fmt.taka(m.stripPrice, bn)),
        ctx.getString(R.string.price_per_box, Fmt.taka(PriceCalculator.boxPrice(info), bn)),
    ) else listOf(ctx.getString(R.string.price_per_unit, Fmt.taka(m.unitPrice, bn)))
}
