# VisionEdgeESP32

Aplikasi Android (**Kotlin + Jetpack Compose**) untuk **deteksi objek, few-shot object training on-device, pembacaan QR/barcode, dan object tracking**, yang mengirim koordinat dan perintah gerak secara real-time ke **ESP32-S3 (BLE)** atau **ESP32 Classic (Bluetooth SPP)**.

Dirancang sebagai alternatif ringan dan hemat biaya pengganti Raspberry Pi untuk proyek robotika, otomasi, dan IoT.

---

## Fitur Utama

1. **Deteksi Objek Lokal (100% On-Device)**
   - **Downloaded TFLite Detector** ([`DownloadedDetectorModule.kt`](app/src/main/java/com/visionedge/esp32/modules/DownloadedDetectorModule.kt)): Unduh model `EfficientDet-Lite0` (4.4 MB) atau `EfficientDet-Lite2` (7.2 MB) langsung dari dalam aplikasi (tab **Setup**).
   - **Pre-trained Objects Fallback** ([`PretrainedObjectModule.kt`](app/src/main/java/com/visionedge/esp32/modules/PretrainedObjectModule.kt)): Deteksi objek umum bawaan Google ML Kit sebelum model TFLite diunduh.
   - **Google Open Images Catalog & Quick Filter** ([`ModelCatalogManager.kt`](app/src/main/java/com/visionedge/esp32/ml/ModelCatalogManager.kt)): Pilih objek spesifik (mis. `person`, `bottle`, `cell phone`, `cup`, atau fetch 600+ kelas Open Images) agar hanya objek yang dipilih yang dikirim ke ESP32.
2. **Few-Shot Object Training di HP** ([`FewShotClassifier.kt`](app/src/main/java/com/visionedge/esp32/ml/FewShotClassifier.kt))
   - Latih objek kustom langsung dari kamera di tab **Train** (cukup beberapa foto sampel per label) dan tersimpan lokal di `trained_classes.json`.
   - Mendukung model embedding TFLite kustom jika Anda menaruh `feature_extractor.tflite` di [`app/src/main/assets/`](app/src/main/assets/README.md).
3. **Pembacaan QR & Barcode Instan** ([`QrScannerModule.kt`](app/src/main/java/com/visionedge/esp32/modules/QrScannerModule.kt))
   - Aktif secara default di tab **Detect**; nilai QR langsung diprioritaskan dan dikirim ke ESP32.
4. **Object Tracking & Koordinat Gerak Robot** ([`SimpleObjectTracker.kt`](app/src/main/java/com/visionedge/esp32/core/SimpleObjectTracker.kt))
   - Memberikan ID tracking (`#1`, `#2`, dst.), smoothing bounding box, offset posisi (`dx`, `dy`), kecepatan (`vx`, `vy`), lebar objek (`w`), dan perintah arah otomatis (`LEFT`, `RIGHT`, `FWD`, `STOP`).
5. **Switch Kamera Depan / Belakang**
   - Ikon switch kamera tersedia di header atas saat berada di tab **Detect** dan **Train**.
6. **Arsitektur Modular** ([`VisionModule.kt`](app/src/main/java/com/visionedge/esp32/core/VisionModule.kt) & [`ModuleRegistry.kt`](app/src/main/java/com/visionedge/esp32/core/ModuleRegistry.kt))
   - Tambah modul baru (mis. OCR, warna, ArUco) cukup dengan mengimplementasikan interface `VisionModule` dan mendaftarkannya di `VisionViewModel.kt`.

---

## Cara Build APK (Android Studio)

1. Buka folder `VisionEdgeEsp32` di **Android Studio**.
2. Pastikan **Gradle JDK** menggunakan **Java 21** (`jbr-21.0.11`, sudah dikonfigurasi di `gradle.properties`).
3. Klik **Sync Project with Gradle Files**.
4. Untuk membuat APK yang bisa langsung diinstal di HP:
   - Klik ikon menu **`≡`** (pojok kiri atas) → **Build** → **Build Bundle(s) / APK(s)** → **Build APK(s)**.
   - Setelah selesai, klik **locate** pada notifikasi untuk mengambil file `app\build\outputs\apk\debug\app-debug.apk`.
   - *(Catatan: Jangan mengambil APK dari `app\build\intermediates\`, karena APK hasil tombol Run menyertakan flag `testOnly` dan ABI emulator).*

---

## Setup Firmware ESP32

### Opsi A: ESP32-S3 / ESP32-C3 (BLE + NeoPixel)
Gunakan sketch [`esp32_firmware/vision_ble_s3/vision_ble_s3.ino`](esp32_firmware/vision_ble_s3/vision_ble_s3.ino):
1. Buka file di Arduino IDE dan pilih board **ESP32S3 Dev Module**.
2. Jika memakai port USB native ESP32-S3, aktifkan **Tools → USB CDC On Boot → Enabled**.
3. Upload ke ESP32-S3, lalu buka **Serial Monitor** (`115200` baud).
4. Indikator LED NeoPixel bawaan (`RGB_BUILTIN` / GPIO 48):
   - **Biru redup**: Advertising (`ESP32S3_VISION`), menunggu koneksi HP
   - **Hijau redup**: Terhubung ke HP
   - **Cyan**: QR / Barcode diterima
   - **Kuning / Amber**: Objek terdeteksi
   - **Hijau terang**: Ping test diterima
   - **Merah redup**: Terputus

### Opsi B: ESP32 Reguler (Bluetooth Classic SPP)
Gunakan sketch [`esp32_firmware/vision_spp_receiver/vision_spp_receiver.ino`](esp32_firmware/vision_spp_receiver/vision_spp_receiver.ino), pair perangkat `ESP32_VISION_NODE` di pengaturan Bluetooth Android, lalu ubah mode di tab **Setup** menjadi **Classic SPP (ESP32)**.

---

## Cara Penggunaan Aplikasi

### 1. Hubungkan ke ESP32-S3 (Tab `Setup`)
1. Buka tab **Setup**.
2. Pastikan mode transport berada di **`BLE (ESP32-S3 / C3)`** (default).
3. Tekan ikon **Refresh** untuk scan BLE, lalu tap **`ESP32S3_VISION`** untuk terhubung.
4. *(Opsional)* Tekan **Send Ping Packet** untuk mengetes koneksi; LED ESP32-S3 akan berkedip hijau dan membalas `ACK:PONG` di Serial Monitor.

### 2. Download Model Cepat & Pilih Objek (Tab `Setup`)
1. Pada bagian **MODEL DOWNLOADER & OPEN IMAGES**, klik **Download** pada **EfficientDet-Lite0 (INT8)** (~4.4 MB).
2. Setelah selesai dan berstatus **ACTIVE**, modul deteksi cepat otomatis aktif.
3. Pilih objek yang ingin dideteksi pada daftar **Quick Objects (TFLite)** (atau klik **Fetch List** untuk mencari dari 600+ kelas Google Open Images).

### 3. Training Objek Kustom (Tab `Train`)
1. Buka tab **Train** dan arahkan objek ke dalam kotak target.
2. Ketik nama label (mis. `baut_m3` atau `bola_merah`) lalu tekan **Capture** beberapa kali dari sedikit variasi sudut.
3. Kelas tersimpan otomatis dan langsung bisa dikenali di tab **Detect**.

### 4. Deteksi, Tracking, & QR (Tab `Detect`)
- Arahkan kamera ke objek atau kode QR.
- Kotak deteksi menampilkan `#<id> <label> <confidence> · <cmd>` (atau `QR: <isi_qr>`).
- Data JSON dikirim otomatis ke ESP32-S3 sesuai interval TX yang diatur di **Setup**.

---

## Format Data JSON ke ESP32

Setiap deteksi dikirim sebagai 1 baris JSON (diakhiri `\n`):

**Deteksi & Tracking Objek:**
```json
{"m":"tflite_det","id":1,"l":"bottle","c":0.85,"x":0.68,"y":0.52,"dx":0.36,"dy":0.04,"vx":0.050,"vy":-0.010,"w":0.24,"cmd":"RIGHT"}
```

**Pembacaan QR / Barcode:**
```json
{"m":"qr","l":"QR","v":"ITEM-001","c":1.00,"x":0.50,"y":0.50,"dx":0.00,"dy":0.00,"vx":0.000,"vy":0.000,"w":0.30}
```

**Keterangan Field:**
- `m`: ID modul (`tflite_det`, `pretrained`, `obj`, `qr`, `ping`)
- `id`: ID object tracking antar frame
- `l`: Nama label objek
- `v`: Isi teks QR/barcode (khusus modul `qr`)
- `c`: Skor confidence (`0.00` – `1.00`)
- `x`, `y`: Titik tengah objek ter-normalisasi (`0.00` – `1.00`)
- `dx`, `dy`: Offset dari tengah layar (`-1.00` kiri/atas s.d. `+1.00` kanan/bawah)
- `vx`, `vy`: Kecepatan pergeseran objek antar frame
- `w`: Lebar relatif bounding box (`0.00` – `1.00`) untuk estimasi jarak
- `cmd`: Saran perintah gerak robot (`LEFT`, `RIGHT`, `FWD`, `STOP`)
## 📱 Download Android App

[![Download APK](https://img.shields.io/badge/Download-APK-green?style=for-the-badge&logo=android)](https://github.com/ilyashilmi699-lang/SMARTPHONE-BASED-COMPUTER-VISION-AND-ROBOT-CONTROL/releases/tag/app)