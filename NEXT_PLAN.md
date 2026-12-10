# Rencana berikutnya

## Antrean update berikutnya
Kerjakan hanya setelah Ronald membalas persis `YES` (kirim mockup dulu untuk perubahan tampilan).

1. **Jendela "What's new" setelah update** (diminta 10 Des 2026, mockup v2 sudah disetujui sebagai konsep)
   - Muncul sekali saat aplikasi pertama kali dibuka setelah update (mis. build 62 → 63); tombol GITHUB + OK.
   - Isi diambil dari rilis GitHub build itu; kalau offline, tampil saat dibuka berikutnya dengan internet.
   - Dipisah per kategori: **✨ NEW** (hijau, fitur baru) dan **🐛 FIXED** (kuning, perbaikan bug).
     Kategori kosong tidak ditampilkan.
   - Kategori yang sama dipakai di deskripsi rilis GitHub dan di kotak kuning update di aplikasi
     → `WHATS_NEW.md` ditulis dengan dua bagian: `### ✨ New` dan `### 🐛 Fixed`.

2. **Share link Workshop → ModSync Update** (ditawarkan 10 Des 2026, belum dijawab)
   - Dari Steam/browser/Discord: tekan lama link → Share → ModSync Update → langsung dialog install / UPDATE.

3. **Warna berbeda untuk mod privat vs publik** (diminta 10 Des 2026, konsep disetujui: **C · Pink**)
   - Warna mod privat: **pink `#FF6FB5`**, dipakai di garis kiri kartu + label **🔒 PRIVATE** di samping nama.
   - Mod privat yang terbaca lewat akun: status tetap hijau/kuning seperti biasa, UPDATE/FORCE aktif;
     hanya garis kiri + label yang pink.
   - Mod privat tanpa akses (anonymous / akun tidak punya akses): status juga pink, tombol REPLACE.
   - Mod publik tetap: hijau (up to date) / kuning (update) / merah (error).
   - Filter ⇅ "🔒 PRIVATE" dan baris ringkasan atas `> private : N mods` (menggantikan `hidden`).
   - Mockup: private_color_mockup (pilihan C).

## Selesai
- Dukungan mod Project Zomboid (B42): sudah ada sejak build ±30.
