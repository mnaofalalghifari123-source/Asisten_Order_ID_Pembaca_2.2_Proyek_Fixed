# Asisten Order ID Pembaca 2.2

Aplikasi pendamping Lalamove Driver Indonesia. Tombol **Mulai otomatisasi** memberi izin untuk membuka kartu yang memenuhi filter dan menjalankan gesture penerimaan. Sesi berakhir ketika Anda menekan **Berhenti**, menutup widget, atau ketika layanan diputus. Baca layar dan formulir pemeriksaan manual juga tersedia.

## Menghasilkan APK di GitHub

1. Ekstrak ZIP. Letakkan isinya langsung di akar repositori, termasuk folder tersembunyi `.github`. File `settings.gradle.kts`, `gradlew`, dan folder `.github/workflows/` berada pada tingkat yang sama. Jika memakai Git, jalankan `git add -A` di akar ini lalu commit dan push.
2. Buka **Actions → Build APK**. Push menjalankan workflow. Anda juga dapat memilih **Run workflow** jika workflow sudah ada pada branch default.
3. Job **build** menjalankan unit test, membangun APK, memeriksa identitas paket serta alignment, dan memverifikasi tanda tangan debug v1 dan v2 dengan Android SDK Build Tools. Artifact baru diunggah setelah pemeriksaan itu lulus. Job **install-test** menginstal artifact yang sama dan membuka MainActivity di emulator Android 14.
4. Buka hasil run, unduh **Artifacts → app-debug**, ekstrak ZIP artifact, lalu gunakan **app-debug.apk** di dalamnya. Nilai SHA-256 APK dan sidik jari sertifikat tersedia di log **Verify package and signatures**.

Untuk build sendiri, gunakan JDK 17, Android SDK Platform 34, Build Tools 34.0.0, dan Gradle Wrapper 8.9 yang disertakan.

```bash
./gradlew testDebugUnitTest assembleDebug
```

Di Windows gunakan `.\gradlew.bat testDebugUnitTest assembleDebug`. Output Gradle berada di `app/build/outputs/apk/debug/app-debug.apk`.

### Identitas tanda tangan

`applicationId` tetap `com.assistant.lalamoveauto.pembaca`. Versi ini memakai `versionCode=4`, minSdk 26 dan targetSdk 34. Gradle membuat tanda tangan debug. Sertifikat debug mengidentifikasi kunci pembuat APK. Persetujuan distribusi dan pemeriksaan Play Protect berjalan tersendiri.

Untuk pembaruan di atas instalasi yang ada, gunakan kunci yang menandatangani instalasi tersebut. Agar build berulang di runner GitHub memakai kunci yang sama, tambahkan repository secret **DEBUG_KEYSTORE_BASE64** berisi Base64 dari debug keystore Android Anda (alias `androiddebugkey`, password standar debug `android`). Pada Linux, `base64 -w 0 ~/.android/debug.keystore` menghasilkan isi secret. Simpan nilainya hanya di pengaturan secret repositori. Pada runner baru tanpa secret, Gradle membuat kunci debug baru dan Android dapat menolak pembaruan karena sertifikat berbeda. Build pertama tetap dapat berjalan tanpa secret.

### Temuan pada lampiran 2.1

Arsip APK lama lulus pemeriksaan integritas ZIP. Blok tanda tangan v2 berisi sertifikat Android Debug. Pemeriksaan kriptografi RSA dan digest konten v2 berhasil. Sidik jari SHA-256 sertifikat lama adalah `135a705c86fbe46156652c2273f5f56bbfc8310e8c9eb62c49f940e94871041b`. Tangkapan layar memperlihatkan Play Protect memblokir pemasangan. Perangkat dapat memblokir pemasangan aplikasi dari sumber luar yang meminta aksesibilitas meskipun berkas ditandatangani dengan benar. Untuk peninjauan salah deteksi, gunakan jalur banding pengembang Google. [Panduan resmi Google Play Protect](https://developers.google.com/android/play-protect/warning-dev-guidance)

## Memakai filter dan widget

1. Buka aplikasi, aktifkan layanan **Asisten Order ID Pembaca** melalui Pengaturan Aksesibilitas, lalu izinkan widget melalui **Pengaturan overlay**. Kembali dan periksa indikator koneksi. Nama menu dapat berbeda antarversi MIUI/HyperOS.
2. Pilih jenis order dan radius jemput. Masukkan tarif minimum sebagai bilangan rupiah, misalnya `40000`, dan nama armada seperti yang ditampilkan Driver, misalnya `Motor` atau `Pickup Bak`. Kosongkan filter armada untuk semua armada. Tarif kosong atau nol menghapus batas tarif. Mode Searah memakai radius khusus 3 atau 4 km serta kata kunci tujuan, dan menerima kedua badge Prioritas/Regular.
3. Ketuk **Mulai otomatisasi**, lalu buka daftar order di **Lalamove Driver**. Tombol **Mulai** di widget juga dapat memulai sesi. Seret pegangan widget supaya tidak menutupi slider. **Berhenti** di salah satu tampilan membatalkan pembacaan dan tindakan tertunda. Gesture yang sudah dikirim ke Android dapat selesai.
4. Untuk cek satu kali, hentikan sesi dan ketuk **Baca layar**. Tombol **Cek** membuka formulir pemeriksaan manual.

## Alur pengambilan order

- Pembaca mengambil kartu terlihat dalam jendela Driver Indonesia (`com.lalamove.global.driver.sea`), mencocokkan filter per kartu dan melewati order terjadwal. Kartu yang tidak memuat data yang diwajibkan filter dilewati. Layanan mengecek ulang kartu saat klik untuk menghadapi perubahan urutan daftar. Jika kartu virtual tidak menyediakan aksi klik, layanan mencoba mengetuk judul penjemputan pada kartu yang sudah cocok.
- Sesudah kartu dibuka, detail dikenali lewat judul atau kontrol penerimaan. Pembaca membandingkan ID, alamat, atau tarif yang unik di antara kartu terlihat. Setelah detail dikenali, layanan memberi jeda 350–600 ms dan membaca kembali tampilan. Angka tersebut adalah waktu tunggu yang dipilih. Pemuatan UI dan pembacaan node dapat menambah latensi.
- Kontrol Geser/Ambil/Terima menentukan batas swipe. Jika kontrol tidak terekspos tetapi judul dan identitas detail dapat dikenali, layanan memakai X 15–88% pada Y 90% layar. Jalur harus berada di dalam jendela Driver aktif dan bebas dari jendela penutup. Durasi gesture 300–450 ms. Widget melaporkan hasil pengiriman gesture. Konfirmasi penerimaan order tetap berasal dari aplikasi Driver.
- Batas tunggu detail lima detik. Jika detail tidak dapat dipastikan, layanan kembali menunggu daftar. Jika halaman detail masih terbuka, kembali ke daftar untuk melanjutkan. Setelah dispatch ada jeda empat detik. Riwayat dalam memori menyimpan hingga 256 identitas percobaan untuk menahan pengulangan.
- Hasil pada perangkat fisik bergantung pada node yang diekspos versi Driver di HP tersebut. Uji emulator dalam workflow memeriksa instalasi dan peluncuran aplikasi. Verifikasi perilaku slider MIUI/HyperOS memerlukan perangkat dengan versi Driver yang digunakan.
