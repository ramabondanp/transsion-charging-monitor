# Charging Monitor

Aplikasi kecil untuk melihat kondisi baterai dan pengisian daya HP secara langsung — berapa persen baterai, seberapa cepat ngecas, seberapa panas, dan berapa lama lagi sampai penuh. Semua angka ter-update otomatis setiap detik.

## Cara pakai

1. Buka aplikasi **Charging Monitor** dari ikonnya (gambar baterai + petir) di daftar aplikasi.
2. Pertama kali dibuka, aplikasi butuh izin root supaya bisa membaca data baterai — tanpa izin, datanya tidak akan muncul. Caranya tergantung jenis root di HP:
   - **KernelSU:** tidak ada popup izin. Buka aplikasi **KernelSU**, masuk ke menu Superuser/Root, cari **Charging Monitor**, lalu aktifkan izinnya. Setelah itu buka lagi aplikasi ini.
   - **Magisk:** biasanya muncul popup izin — tap **Izinkan / Allow**.
3. Setelah itu aplikasi langsung jalan sendiri. Tidak ada tombol yang perlu dipencet — tutup aplikasi cukup dengan swipe keluar dari menu Recent, atau tekan tombol Home.

## Membaca layar

- **Angka persen besar** di atas: sisa baterai saat ini.
  - **Hijau** = sedang ngecas normal
  - **Oranye** = ngecas dan baterai sudah di bawah 20%
  - **Merah** = baterai sudah di bawah 10%
  - **Biru** = tidak sedang ngecas (baterai sedang dipakai)
- **"Penuh lagi ~59 mnt 5 dtk"** = perkiraan waktu sampai baterai penuh.
- **5,000 mAh** = ukuran/kapasitas baterai HP ini.
- **Siklus 1031** = baterai sudah melewati 1031 kali siklus penuh (dari kosong ke penuh). Makin tinggi, baterai makin tua umurnya.

Kartu-kartu kecil di bawahnya:

- **VBUS** — tegangan listrik dari charger yang masuk ke HP (dalam Volt). Kalau tidak ada charger yang tercolok, kartu ini tampil "--".
- **ARUS** — derasnya listrik yang masuk saat ngecas, atau derasnya listrik yang keluar dari baterai saat tidak ngecas (tanda minus = baterai sedang terkuras).
- **DAYA** — kekuatan cas dalam Watt. Semakin besar, semakin cepat baterai keisi. Saat tidak ngecas, angka ini menunjukkan daya yang sedang dipakai HP dari baterai.
- **BATERAI** — tegangan baterai itu sendiri, plus arus keluar-masuknya.
- **SUHU** — panas baterai sekarang. Di atas 40°C itu sudah mulai panas; di atas 45°C sebaiknya pelankan kecepatan cas (lihat bagian tombol di bawah).
- **TIPE CHARGER** — jenis charger yang terdeteksi (misalnya "PD with PPS" dari charger USB-C, atau "USB DCP" dari powerbank) dan mode kecepatan cas yang sedang aktif.

## Grafik di tengah layar

Grafik itu menunjukkan gerakan **Daya** (garis hijau) dan **Arus** (garis oranye) dari waktu ke waktu, jadi kelihatan apakah cas sedang kencang, turun, atau stabil. Saat charger dicabut, grafik tetap jalan dan menunjukkan arus baterai yang sedang terkuras — berguna untuk melihat apakah ada aplikasi yang boros baterai. Kalau tidak ada charger dan tidak ada arus sama sekali, muncul tulisan "Charger tidak terhubung".

## Tombol kecepatan cas

Ada tiga tombol: **HYPER**, **SMART**, dan **LOW-TEMP**. Tombol yang menyala hijau adalah mode yang sedang aktif.

- **HYPER** — cas paling cepat. Paling enak kalau lagi buru-buru, tapi baterai jadi lebih panas.
- **SMART** — cas normal/pintar untuk pemakaian sehari-hari.
- **LOW-TEMP** — cas pelan khusus saat baterai panas, supaya tidak makin panas.

Tips praktis: kalau baterai terasa panas atau SUHU menunjukkan angka tinggi, pindah ke **LOW-TEMP**. Kalau mau cepat penuh, pakai **HYPER**. Tombol-tombol ini hanya bisa dipakai saat charger tercolok; saat tidak ngecas tombolnya mati/gelap sendiri.

## Data mentah di paling bawah

Bagian **"Data sysfs mentah"** yang tertutup secara default adalah angka-angka detail di balik layar. Ini tidak perlu dibuka untuk pemakaian biasa — buka saja kalau kamu memang sedang ingin mengecek satu angka tertentu. Tap judulnya untuk membuka/menutup.

## Kalau ada masalah

- **Layar kosong / angka tidak muncul:** izin root untuk aplikasi ini belum diberikan. Di KernelSU izin harus diaktifkan manual (tidak ada popup): buka aplikasi **KernelSU** → menu Superuser/Root → cari **Charging Monitor** → aktifkan, lalu buka lagi aplikasi ini. Di Magisk, tap **Izinkan / Allow** pada popup yang muncul.
- **Kartu VBUS/ARUS/DAYA/TIPE menampilkan "--":** itu normal saat charger tidak tercolok. Colokkan charger, kartunya akan terisi sendiri.
- **Baru dibuka terasa lambat beberapa detik:** normal, aplikasi sedang membaca data pertama kali. Setelah itu update-nya per detik.

## Catatan

- Aplikasi ini khusus untuk HP yang sudah di-root.
- Pengukuran dilakukan langsung dari sistem HP, jadi angkanya real-time — bukan perkiraan dari aplikasi.
