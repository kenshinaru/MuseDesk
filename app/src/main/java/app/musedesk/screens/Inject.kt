package app.musedesk.screens

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.musedesk.DeskViewModel
import app.musedesk.components.AppButton
import app.musedesk.components.ButtonKind
import app.musedesk.components.EmptyPanel
import app.musedesk.components.Feedback
import app.musedesk.components.FeedbackSheet
import app.musedesk.components.Field
import app.musedesk.components.Pick
import app.musedesk.data.DeskState
import app.musedesk.data.TokenStatus
import app.musedesk.data.presetLabel
import app.musedesk.theme.Dimens
import app.musedesk.theme.Hint
import app.musedesk.theme.Panel
import app.musedesk.theme.tr
import app.musedesk.web.InjectClient
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.UUID

private fun rupiah(n: Int): String =
    "Rp " + "%,d".format(n).replace(',', '.')

private fun statusLabel(status: String): String = when (status) {
    "pending" -> tr("Waiting for payment", "Menunggu pembayaran")
    "paid" -> tr("Payment received", "Pembayaran diterima")
    "processing" -> tr("Injecting tokens…", "Menyuntik token…")
    "delivered" -> tr("Done", "Selesai")
    "failed" -> tr("Injection failed", "Suntik gagal")
    "cancelled" -> tr("Cancelled", "Dibatalkan")
    "expired" -> tr("Expired", "Kedaluwarsa")
    else -> status
}

@Composable
internal fun InjectPage(vm: DeskViewModel, state: DeskState, back: () -> Unit) {
    val scope = rememberCoroutineScope()
    val museAccounts = remember(state.accounts) {
        // Akun yang halamannya tertidur tetap bisa: kodenya dibaca dari server, bukan dari halaman.
        state.accounts.filter {
            it.isMuseAi && (vm.engine.hasMuseSession(it.id) ||
                state.usage[it.id]?.token?.status.let { s -> s == TokenStatus.AKTIF || s == TokenStatus.TERBATAS })
        }
    }
    var accountId by remember { mutableStateOf(museAccounts.firstOrNull()?.id) }
    var qtyText by remember { mutableStateOf("1") }
    var unitPrice by remember { mutableStateOf<Int?>(null) }
    // Sisa slot invite akun terpilih (uses_remaining); -1 = belum diketahui.
    var remaining by remember { mutableStateOf(-1) }
    var maxUses by remember { mutableStateOf(-1) }
    var refFor by remember { mutableStateOf<String?>(null) }
    var refCode by remember { mutableStateOf("") }
    val qtyCap = if (remaining >= 0) remaining else 30
    val qty = qtyText.toIntOrNull()?.coerceIn(0, 999) ?: 0

    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("inject-order", android.content.Context.MODE_PRIVATE) }
    fun saveOrder(o: InjectClient.Order?) {
        if (o == null || o.status !in setOf("pending", "paid", "processing")) {
            prefs.edit().clear().apply(); return
        }
        prefs.edit()
            .putString("oid", o.oid).putString("token", o.accessToken)
            .putString("status", o.status).putInt("pay", o.payAmount)
            .putInt("qty", o.qty).putInt("unit", o.unitPrice).putInt("total", o.total)
            .putString("exp", o.expiresAt).putInt("done", o.done)
            .apply()
    }
    var order by remember {
        mutableStateOf(
            prefs.getString("oid", null)?.let { oid ->
                InjectClient.Order(
                    oid, prefs.getString("token", "").orEmpty(),
                    prefs.getString("status", "pending").orEmpty(),
                    prefs.getInt("pay", 0), prefs.getInt("qty", 0),
                    prefs.getInt("unit", 0), prefs.getInt("total", 0),
                    prefs.getString("exp", null), prefs.getInt("done", 0),
                    null, false, null
                )
            }
        )
    }
    LaunchedEffect(order) { saveOrder(order) }
    var qrBytes by remember { mutableStateOf<ByteArray?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val device = remember { vm.injectDeviceId() }

    // Harga resmi HANYA dari server.
    LaunchedEffect(Unit) {
        vm.inject.price().let { if (it.ok && it.data != null) { unitPrice = it.data; } }
    }

    // Baca uses_remaining akun terpilih supaya jumlah dibatasi sisa slotnya.
    LaunchedEffect(accountId) {
        val acc = accountId ?: return@LaunchedEffect
        remaining = -1; maxUses = -1; refCode = ""; refFor = null
        val ref = vm.injectRefCode(acc)
        if (accountId == acc) {
            remaining = ref.usesRemaining; maxUses = ref.maxUses
            refCode = ref.code; refFor = acc
            if (ref.usesRemaining in 1..30 && (qtyText.toIntOrNull() ?: 1) > ref.usesRemaining)
                qtyText = ref.usesRemaining.toString()
        }
    }

    // Auto-poll status + ambil QR selama order aktif. Keluar layar = berhenti;
    // kembali ke layar = jalan lagi (memenuhi "cek otomatis + saat balik ke layar").
    val active = order?.oid
    LaunchedEffect(active) {
        val cur = order ?: return@LaunchedEffect
        if (cur.status == "pending" && qrBytes == null) {
            qrBytes = vm.inject.qr(cur.oid, cur.accessToken, device)
        }
        while (isActive) {
            val o = order ?: break
            if (o.status !in setOf("pending", "paid", "processing")) break
            delay(4_000)
            val r = vm.inject.status(o.oid, o.accessToken, device)
            if (r.ok && r.data != null) {
                order = r.data.copy(accessToken = o.accessToken)
            }
        }
    }

    ToolScaffold(tr("Inject Token", "Suntik Token"), back) {
        when {
            museAccounts.isEmpty() -> EmptyPanel(
                tr("No signed-in Muse account", "Belum ada akun Muse yang login"),
                tr("Open a Muse account and sign in first, then come back.",
                    "Buka akun Muse dan login dulu, lalu kembali ke sini.")
            )

            order == null -> Column(verticalArrangement = Arrangement.spacedBy(Dimens.section)) {
                Panel {
                    val names = museAccounts.map { it.name.ifBlank { presetLabel(it.url) } }
                    val index = museAccounts.indexOfFirst { it.id == accountId }.coerceAtLeast(0)
                    Pick(tr("Target Muse account", "Akun Muse tujuan"), names[index], names) {
                        accountId = museAccounts[it].id
                    }
                    if (remaining >= 0) Hint(tr(
                        "Remaining slots for this account: $remaining" +
                            if (maxUses > 0) " of $maxUses" else "",
                        "Sisa slot akun ini: $remaining" +
                            if (maxUses > 0) " dari $maxUses" else ""))
                    else Hint(tr("Checking remaining slots…", "Mengecek sisa slot…"))
                    Field(tr("Quantity (×1B), max $qtyCap", "Jumlah custom (×1B), maks $qtyCap"), qtyText) { v ->
                        qtyText = v.filter { it.isDigit() }.take(2)
                    }
                    if (remaining == 0) Hint(tr(
                        "This account is full — no slots left to inject.",
                        "Akun ini sudah penuh — tidak ada slot tersisa untuk disuntik."))
                    else if (qty > qtyCap) Hint(tr(
                        "Quantity exceeds the remaining slots ($qtyCap).",
                        "Jumlah melebihi sisa slot ($qtyCap)."))
                    unitPrice?.let { p ->
                        Text(
                            tr("Total: ", "Total: ") + rupiah(p * qty),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Hint(tr(
                        "Pay the exact QRIS amount shown. Status is checked automatically — there is no check button, only Cancel. Price and delivery are decided by the server; the app never sends your Muse cookie or password.",
                        "Bayar persis nominal QRIS yang muncul. Status dicek otomatis — tidak ada tombol cek, cuma Batalkan. Harga dan pengiriman ditentukan server; aplikasi tidak pernah mengirim cookie atau password Muse kamu."
                    ))
                }
                AppButton(
                    if (busy) tr("Preparing…", "Menyiapkan…") else tr("Inject token", "Suntik Token"),
                    enabled = !busy && accountId != null && unitPrice != null && qty in 1..qtyCap && remaining != 0,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        val acc = accountId ?: return@AppButton
                        busy = true
                        scope.launch {
                            val ref = if (refFor == acc && refCode.isNotBlank())
                                DeskViewModel.RefCode(refCode, usesRemaining = remaining, maxUses = maxUses)
                            else vm.injectRefCode(acc)
                            if (ref.usesRemaining >= 0 && qty > ref.usesRemaining) {
                                busy = false
                                remaining = ref.usesRemaining; maxUses = ref.maxUses
                                error = tr("Quantity exceeds the remaining slots (${ref.usesRemaining}).",
                                    "Jumlah melebihi sisa slot (${ref.usesRemaining}).")
                                return@launch
                            }
                            if (ref.code.isBlank()) {
                                busy = false
                                error = ref.problem
                                return@launch
                            }
                            val idem = "a-" + UUID.randomUUID().toString().replace("-", "")
                            val r = vm.inject.create(device, idem, ref.code, qty)
                            busy = false
                            if (r.ok && r.data != null) {
                                qrBytes = null
                                order = r.data
                            } else {
                                error = r.error ?: tr("Failed to create order.", "Gagal membuat order.")
                            }
                        }
                    }
                )
            }

            else -> {
                val o = order!!
                OrderView(
                    order = o, qrBytes = qrBytes, busy = busy,
                    onCancel = {
                        busy = true
                        scope.launch {
                            val r = vm.inject.cancel(o.oid, o.accessToken, device)
                            busy = false
                            if (r.ok) order = o.copy(status = "cancelled")
                            else error = r.error ?: tr("Cannot cancel.", "Tidak bisa dibatalkan.")
                        }
                    },
                    onDone = { order = null; qrBytes = null; qtyText = "1"; refFor = null }
                )
            }
        }
    }

    error?.let {
        FeedbackSheet(Feedback.ERROR, tr("Inject Token", "Suntik Token"), it, dismiss = { error = null })
    }
}

@Composable
private fun OrderView(
    order: InjectClient.Order,
    qrBytes: ByteArray?,
    busy: Boolean,
    onCancel: () -> Unit,
    onDone: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(Dimens.section)) {
        when (order.status) {
            "pending" -> Panel {
                Text(
                    rupiah(order.payAmount),
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center
                )
                Hint(tr(
                    "Scan this QRIS and pay the EXACT amount above (the last digits make it unique).",
                    "Scan QRIS ini dan bayar PERSIS nominal di atas (digit terakhir bikin unik)."
                ))
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    val bmp = remember(qrBytes) {
                        qrBytes?.let { runCatching { BitmapFactory.decodeByteArray(it, 0, it.size) }.getOrNull() }
                    }
                    if (bmp != null) Image(
                        bmp.asImageBitmap(), contentDescription = "QRIS",
                        modifier = Modifier.fillMaxWidth(0.72f).aspectRatio(1f).padding(top = 4.dp)
                    ) else CircularProgressIndicator(Modifier.padding(32.dp))
                }
            }

            "paid", "processing" -> Panel {
                Column(
                    Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    CircularProgressIndicator(Modifier.size(36.dp))
                    Text(statusLabel(order.status), style = MaterialTheme.typography.titleMedium)
                    Hint(tr(
                        "Payment confirmed. Tokens are being injected into your account — keep this open a moment.",
                        "Pembayaran terkonfirmasi. Token sedang disuntik ke akunmu — biarkan sebentar."
                    ))
                }
            }

            "delivered" -> Panel {
                Text(
                    tr("✓ Done", "✓ Selesai"),
                    style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold
                )
                Hint(tr(
                    "${order.done} ×1B token injected. Check your Muse account balance.",
                    "${order.done} ×1B token tersuntik. Cek saldo akun Muse kamu."
                ))
            }

            else -> Panel {
                Text(statusLabel(order.status), style = MaterialTheme.typography.titleMedium)
                Hint(tr(
                    "No charge was delivered for an unpaid or cancelled order.",
                    "Order yang belum dibayar atau dibatalkan tidak diproses."
                ))
            }
        }

        when (order.status) {
            "pending" -> AppButton(
                tr("Cancel", "Batalkan"),
                kind = ButtonKind.DANGER, enabled = !busy,
                modifier = Modifier.fillMaxWidth(), onClick = onCancel
            )
            "paid", "processing" -> {}
            else -> AppButton(
                tr("Close", "Tutup"), kind = ButtonKind.TONAL,
                modifier = Modifier.fillMaxWidth(), onClick = onDone
            )
        }
    }
}
