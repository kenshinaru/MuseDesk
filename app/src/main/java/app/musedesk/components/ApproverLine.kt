package app.musedesk.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.musedesk.R
import app.musedesk.approver.ApproverState
import app.musedesk.approver.ApproverStatus
import app.musedesk.theme.tr

/** Keterangan singkat status approver; null bila tidak ada yang perlu ditampilkan. */
internal fun approverText(enabled: Boolean, alive: Boolean, status: ApproverStatus?): String? = when {
    !alive -> null
    !enabled -> tr("Approver off", "Approver mati")
    status == null -> tr("Approver waiting for sign-in", "Approver menunggu login")
    else -> listOf(
        when (status.state) {
            ApproverState.CONNECTING -> tr("Approver connecting", "Approver menyambung")
            ApproverState.ACTIVE -> tr("Approver on", "Approver aktif")
            ApproverState.RETRYING -> tr("Approver reconnecting", "Approver menyambung ulang")
            ApproverState.NEEDS_LOGIN -> tr("Approver waiting for sign-in", "Approver menunggu login")
            ApproverState.VM_MISMATCH -> tr("Approver rejected by Muse", "Approver ditolak Muse")
        },
        if (status.stuck > 0) tr("${status.stuck} need you", "${status.stuck} perlu manual") else "",
        if (status.approved > 0) tr("${status.approved} approved", "${status.approved} disetujui") else "",
        status.lastDomain
    ).filter { it.isNotBlank() }.joinToString(" · ")
}

/** Keadaan approver tanpa rinciannya, untuk kartu Layanan yang punya sakelarnya. */
internal fun serviceText(enabled: Boolean, alive: Boolean, status: ApproverStatus?): String = when {
    !enabled -> tr("Approver off", "Approver mati")
    !alive -> tr("On, account is asleep", "Nyala, akunnya lagi tidur")
    else -> approverText(true, true, status?.copy(approved = 0, lastDomain = "", stuck = 0)).orEmpty()
}

@Composable
fun ApproverLine(
    text: String, status: ApproverStatus?, modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines: Int = 1,
    style: TextStyle = MaterialTheme.typography.bodySmall
) {
    val trouble = status != null &&
        (status.stuck > 0 || status.state == ApproverState.VM_MISMATCH)
    Row(modifier, Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
        Glyph(
            if (trouble) R.drawable.line_warning else R.drawable.line_rules, 14,
            color
        )
        Text(
            text, style = style, color = color,
            maxLines = maxLines, overflow = TextOverflow.Ellipsis
        )
    }
}
