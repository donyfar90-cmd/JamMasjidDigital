# Panduan Build dan Update Jam Masjid V2 (Tanpa Keystore)

Proyek ini memakai **debug APK**. GitHub Actions akan membuat dan menandatangani APK secara otomatis memakai debug key bawaan Android/Gradle. Anda tidak perlu membuat keystore, mengisi GitHub Secrets, atau mengunggah file kunci.

## Build APK
1. Upload isi folder proyek `Jam-Maajid-V2-main` ke repository GitHub.
2. Buka tab **Actions**.
3. Pilih workflow **Build Jam Masjid V2 APK (Tanpa Keystore)**.
4. Tekan **Run workflow** dan tunggu sampai selesai.
5. Buka hasil workflow yang berhasil, lalu unduh artifact **JamMasjid-V2-apk**.
6. Ekstrak ZIP artifact untuk mendapatkan `JamMasjid-V2.apk`.

## Penting tentang pemasangan update
Karena tidak memakai keystore tetap, GitHub Actions dapat membuat debug key berbeda pada build berikutnya. Android mungkin menolak memasang APK baru di atas versi sebelumnya dengan pesan konflik tanda tangan.

Jika muncul pesan tersebut:
- Cadangkan data/pengaturan penting terlebih dahulu.
- Hapus aplikasi Jam Masjid yang lama, lalu pasang APK baru.
- **Menghapus aplikasi dapat menghapus data lokal aplikasi**, termasuk pengaturan dan media yang tersimpan di dalam aplikasi. Pastikan ada cadangan sebelum melakukannya.

Jika Anda ingin memasang update berulang kali tanpa menghapus aplikasi dan tanpa kehilangan data, diperlukan satu kunci tanda tangan yang sama untuk setiap build. Itu berarti tetap perlu menyimpan keystore secara aman. Pilihan tanpa keystore ini mengutamakan kemudahan build, bukan jaminan update di atas instalasi lama.

Jangan ubah `applicationId`, port server, atau kunci penyimpanan lokal jika ingin menjaga kompatibilitas data.
