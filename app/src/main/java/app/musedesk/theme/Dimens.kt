package app.musedesk.theme

import androidx.compose.ui.unit.dp

/** Satu sumber ukuran untuk semua layar. Tambah/ubah di sini, bukan angka lepas di layar. */
object Dimens {
    /** Target sentuh minimum sekaligus tinggi tombol standar. */
    val touch = 48.dp
    /** Lebar isi maksimum; di landscape/tablet isi ditengahkan, tidak melar selebar layar. */
    val contentMax = 640.dp
    /** Mulai lebar ini tab bar & header chat memakai susunan mendatar yang pendek. */
    val wide = 600.dp

    val screen = 16.dp
    val section = 12.dp
    val panel = 16.dp
    val gap = 8.dp
}
