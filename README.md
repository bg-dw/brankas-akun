# Brankas Akun — Android native Kotlin

Aplikasi penyimpanan akun pribadi untuk Android. Versi 1.2.3 adalah APK debug-signed untuk pengujian/pemakaian pribadi, bukan rilis Play Store.

Package versi ini adalah `id.brankasakun`, menyesuaikan konfigurasi Firebase yang diunggah. Karena package berubah dari v1.0.0 (`id.irma.brankasakun`), APK v1.2.3 terinstall sebagai aplikasi terpisah dan vault lokal lama tidak otomatis terbawa. Bila sudah membuat vault di v1.0.0, ekspor backup terenkripsinya dari aplikasi lama, masuk dengan Google di v1.2.3 memakai email yang sama, lalu impor backup tersebut dari layar setup.

## Cara install dan setup

1. Salin `BrankasAkun-debug.apk` ke HP Android.
2. Ketuk file APK. Jika Android meminta izin, izinkan instalasi dari aplikasi Files/browser yang dipakai untuk membuka APK.
3. Selesaikan instalasi, lalu buka **Brankas Akun**.
4. Ketuk **Masuk dengan Google** dan pilih akun Google pemilik brankas. Jangan masukkan password Google ke aplikasi ini; pilihan akun ditangani Android/Google. Jika muncul pesan akun Google tidak ditemukan, pilih **Masuk lewat browser** pada dialog, atau ketuk tombol **Masuk lewat browser** di layar login. Halaman Google/Firebase akan terbuka di tab browser aman untuk memilih/masuk akun.
5. Setelah login Firebase berhasil, email akun Google tampil sebagai email terdaftar dan tidak diketik bebas.
6. Buat master password kuat dan PIN 6 digit, lalu simpan recovery key di tempat aman terpisah dari HP.
7. Pada pemakaian berikutnya: bila sesi Google masih ada dan emailnya cocok, langsung masukkan PIN/master password. Bila sesi berakhir atau email berbeda, aplikasi meminta login Google yang benar terlebih dahulu.

> **Peringatan recovery key:** recovery key hanya ditampilkan saat setup. Jika master password dan recovery key sama-sama hilang, data tidak dapat dipulihkan. Login Google/email saja tidak dapat membuka enkripsi.

## Tampilan 1.2.3

- Tema clean modern biru-putih lembut dengan dekorasi lingkaran, logo gelombang biru dalam squircle putih, field/kartu putih membulat besar, dan tombol utama biru gradasi.
- Teks layar diringkas; peringatan penting (recovery key, PIN hanya untuk HP ini, backup terenkripsi) tetap tampil singkat atau di dialog.
- Layar login hanya memiliki dua aksi masuk: **Masuk dengan Google** dan **Masuk lewat browser**. Tidak ada Facebook, Discord, atau login email/password.
- Setelah vault terbuka ada navigasi bawah tepat tiga menu: **Brankas** (daftar/cari/tambah akun), **Backup** (ekspor, bagikan Drive/Gmail, impor, status), dan **Setting** (ikon roda gigi; PIN cepat, status Google, keluar Google, kunci sekarang, info enkripsi).
- Aksi per akun memakai tombol ikon kecil membulat berlabel pendek: salin username, salin password, edit, hapus, plus ikon mata untuk tampil/sembunyi password.
- Form tambah/edit akun mengikuti komposisi referensi: logo ringkas, field berikon, generator password minimalis, Simpan gradasi berpanah, Batal sebagai tautan.
- Mode gelap navy/biru dapat diaktifkan dengan ikon bulan/matahari di kanan atas; preferensinya disimpan lokal.
- Konten menghormati inset status bar/navigation bar (ikon aplikasi dan switch tema tidak lagi tertutup ikon baterai/sinyal), navbar bawah berproporsi tetap dan terangkat di atas navigation/gesture bar, dan menu **Keamanan** berganti nama menjadi **Setting** dengan ikon roda gigi.
- v1.2.3 memperbaiki ikon Backup pada navbar menjadi kotak arsip yang utuh dan membedakan ikon Ekspor file (panah keluar ke atas dari tray) dari Impor/pulihkan (panah masuk ke bawah ke tray); ikon Pulihkan backup juga memakai ikon impor.
- v1.2.2 menyederhanakan startup/system bars memakai AndroidX compat insets setelah laporan force close saat aplikasi dibuka pada v1.2.1; styling system bar tidak lagi dapat menjatuhkan startup.

## Fitur yang aktif

- Firebase Authentication dengan Sign in with Google melalui Android Credential Manager sebagai jalur utama. Jika Android tidak menemukan akun Google di HP, tersedia fallback **Masuk lewat browser** memakai Firebase OAuth provider Google di tab browser aman, termasuk pemulihan hasil bila Activity direkreasi. Aplikasi tidak meminta password Google di UI-nya.
- Gerbang email Google: setup dan pembukaan vault hanya dilanjutkan bila email sesi Google cocok dengan email vault/backup.
- Tombol keluar dari akun Google yang juga mengunci vault dan langsung kembali ke halaman awal/login Google tanpa menunggu callback Credential Manager (perbaikan freeze saat keluar sejak v1.1.2).
- Vault lokal terenkripsi AES-256-GCM dengan kunci vault acak.
- Master password memakai PBKDF2-HMAC-SHA256 600.000 iterasi dan salt acak 32 byte untuk membungkus kunci vault.
- Recovery key acak 256-bit untuk pemulihan dan pembuatan master password/PIN baru.
- PIN 6 digit hanya untuk unlock cepat lokal; salinan kunci vault untuk PIN dibungkus kunci AES Android Keystore, verifikasi PIN memakai PBKDF2 120.000 iterasi, ada lockout bertingkat, dan PIN dinonaktifkan setelah 10 kali salah.
- CRUD akun, pencarian, tampil/sembunyi password, salin username/password terpisah, pembersihan clipboard sekitar 30 detik, dan generator password kuat.
- Auto-lock setelah 5 menit tidak aktif atau sekitar 3 menit di latar belakang, tombol kunci sekarang, dan `FLAG_SECURE` untuk mencegah screenshot/pratinjau aplikasi.
- Ekspor dan impor file backup `.brankasbackup` yang hanya berisi ciphertext + metadata enkripsi.
- Bagikan backup terenkripsi melalui share sheet Android, misalnya ke Google Drive atau Gmail secara manual.
- Backup lokal terjadwal harian dengan JobScheduler; file backup terenkripsi disimpan di penyimpanan internal aplikasi dan statusnya ditampilkan di aplikasi.

## Fitur yang belum aktif

Login Google/Firebase tidak otomatis memberi izin Google Drive, dan email reset password Firebase tidak berlaku untuk akun Google-only. Karena itu fitur berikut **belum aktif dan tidak dipalsukan**:

- Pengiriman reset PIN/master password ke email. Gunakan recovery key untuk pemulihan.
- Pengiriman backup otomatis ke Google Drive/Gmail dari server/cron. Gunakan ekspor/bagikan backup terenkripsi secara manual untuk tahap ini.

## Jika login Google gagal

### Pesan "akun Google tidak ditemukan" / tidak ada akun Google di HP

Artinya Android Credential Manager tidak menemukan akun Google yang dapat dipakai di HP tersebut. Ada dua cara:

1. **Masuk lewat browser (paling cepat):** pada dialog yang muncul pilih **Masuk lewat browser**, atau ketuk tombol **Masuk lewat browser** di layar login. Halaman Google/Firebase terbuka di tab browser aman; pilih akun atau masuk di halaman tersebut, lalu kembali ke aplikasi. Setelah berhasil, email Google menjadi email terdaftar dan PIN/master password tetap diperlukan.
2. **Tambahkan akun Google ke Android:** buka **Pengaturan Android > Sandi & akun** (di sebagian HP namanya **Akun** atau **Pengguna & akun**) **> Tambah akun > Google**, masuk dengan akun pemilik brankas, lalu kembali ke Brankas Akun dan ketuk **Masuk dengan Google**.

### Pemeriksaan lain

1. Pastikan HP terhubung ke internet.
2. Pastikan provider **Google** aktif di Firebase Console > Authentication > Sign-in method.
3. Pastikan SHA-1 sertifikat debug berikut terdaftar di Firebase Console > Project settings > Your apps > aplikasi Android `id.brankasakun` > SHA certificate fingerprints:

   `77:70:EE:F1:17:88:C9:66:A3:81:BC:EA:25:87:21:27:AB:77:52:7C`

4. Setelah menambahkan SHA-1, unduh ulang `google-services.json` bila Firebase Console memintanya, ganti `app/google-services.json`, lalu build ulang APK.
5. Jika email yang dipilih berbeda dari email vault, keluar dari akun Google di aplikasi lalu masuk dengan akun yang benar.

## Keamanan dan batasan

- Jangan memasukkan password Google ke aplikasi ini.
- Login Google hanya memeriksa pemilik; PIN/master password tetap diperlukan untuk membuka enkripsi.
- PIN bukan pelindung file backup. File backup hanya dapat dibuka dengan master password atau recovery key.
- Backup terenkripsi tetap harus dijaga; master password yang lemah dapat ditebak secara offline.
- APK debug-signed cocok untuk pengujian pribadi. Untuk distribusi luas, buat release signing key sendiri, simpan keystore dengan aman, tambahkan SHA-1 release ke Firebase, dan unduh konfigurasi terbaru bila diminta.

## Build

Stack: Kotlin 2.0.20, Android Gradle Plugin 8.5.2, Gradle 8.7, JDK 17, compile/target SDK 35, min SDK 26, Firebase BoM 33.4.0, AndroidX Credentials 1.3.0, Google ID 1.1.1.

Letakkan konfigurasi Firebase di `app/google-services.json`, lalu di komputer normal/Android Studio:

```bash
./gradlew testDebugUnitTest assembleDebug
```

APK debug hasil build berada di `app/build/outputs/apk/debug/app-debug.apk`.

Di VM Muse, Gradle dijalankan dengan `--no-daemon`, `java.net.preferIPv4Stack=true`, proxy egress, dan truststore yang memuat CA egress agar daemon serta unduhan dependensi dapat berjalan. Fallback manual lama tidak lagi dipakai sejak v1.1.0 karena aplikasi kini memiliki dependensi Firebase/AndroidX dan resource/manifest yang harus digabungkan oleh Gradle.
