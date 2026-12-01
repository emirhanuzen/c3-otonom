# OTONOM-C3 Arayüz Tasarım Rehberi

Bu dosya, OTONOM-C3 operatör arayüzünün (`core/src/main/resources/static/`) nasıl görünmesi ve davranması gerektiğini tanımlar. Arayüzde yapılan her değişiklik bu rehbere uymalıdır. Rehberle çelişen bir istek gelirse önce çelişkiyi belirt.

Hedef: savunma ve havacılık komuta-kontrol (C2/C3) yer istasyonlarının sakin, yoğun ve hataya dayanıklı ekran dili. "Havalı" görünmek değil, operatörün **uzun vardiyada, stres altında, yanlış okumadan** karar vermesi.

Referanslar (ilke düzeyinde, birebir kopya değil):
- **ISA-101**: yüksek performanslı HMI. Normal durum sade ve gri; renk sadece anormal durum için.
- **ISA-18.2**: alarm yönetimi. Onay (ack) ile kapanma (clear) ayrı; alarm önceliklendirmesi.
- **MIL-STD-1472**: insan faktörleri, okunabilirlik, kontrol yerleşimi.
- **MIL-STD-2525 / NATO APP-6**: harita sembolojisi (dost/düşman/bilinmeyen, hava aracı).

---

## 1. Temel ilkeler

1. **Sessiz normal, yüksek sesli anormal.** Her şey yolundayken ekran neredeyse tek renkli (gri tonlar) olmalı. Göze batan her renk bir şey anlatmalı: uyarı, kritik durum, seçim. Dekoratif renk, gradyan, parlama yok.
2. **Önce durum, sonra detay.** Operatör 2 saniyede "filo iyi mi?" sorusunu cevaplayabilmeli: üst şerit + İHA listesindeki durum noktaları + alarm rozeti. Ayrıntı ancak tıklayınca.
3. **Harita kutsaldır.** Ekranın en az %70'i harita. Paneller kenarlarda, yarı saydam ve kapanabilir. Hiçbir panel haritanın merkezini kalıcı olarak kapatmaz.
4. **Tehlikeli eylem iki adım.** Havalan, Eve dön, İniş, Motoru kapat, görev başlat: önce seçim, sonra açık metinli onay ("IHA-2 60 m'ye havalanacak"). Onay butonu eylemin adını taşır ("Havalan"), "Tamam" değil.
5. **Neden pasif?** Kullanılamayan her kontrol, sebebini yanında ya da tooltip'te söyler. Sessizce gri buton yok.
6. **Bayat veri belli olur.** Bağlantı gecikmeli veya kayıpsa o İHA'nın tüm değerleri soluklaşır (opacity 0.5) ve "son veri: 12 sn önce" yazar. Eski veri asla canlı veri gibi görünmez.
7. **Tutarlılık.** Aynı kavram her yerde aynı renk, aynı ikon, aynı kelime. İHA rengi listede, izde, kartta, görevde aynı.

## 2. Renk sistemi (koyu tema, varsayılan)

Tüm renkler `:root` üzerinde CSS değişkeni olarak tanımlanır; kodda doğrudan hex yazılmaz.

| Token | Değer | Kullanım |
|---|---|---|
| `--bg-0` | `#0b0e12` | Uygulama arka planı |
| `--bg-1` | `#12161c` | Panel, çekmece, kart |
| `--bg-2` | `#1a2028` | Panel içi bölüm, hover |
| `--line` | `#2a323d` | Kenarlık, ayraç (1 px) |
| `--text-1` | `#e6eaf0` | Ana metin |
| `--text-2` | `#9aa5b1` | İkincil metin, etiket |
| `--text-3` | `#5f6b78` | Pasif, devre dışı |
| `--accent` | `#4da3ff` | Seçim, odak halkası, birincil eylem |
| `--ok` | `#3fb950` | Çevrimiçi, başarılı komut |
| `--warn` | `#d29922` | Uyarı alarmı, gecikmeli bağlantı |
| `--crit` | `#f85149` | Kritik alarm, kayıp bağlantı, yasak bölge ihlali |
| `--zone-perm` | `#b62324` | Kalıcı yasak bölge (dolgu %18 opaklık) |
| `--zone-temp` | `#d29922` | Geçici bölge |
| `--zone-mission` | `#a371f7` | Görev bölgesi |

Kurallar:
- `--ok` yeşili **sadece** durum noktalarında ve başarı bildiriminde. Büyük yeşil alan yok; normal durum gri anlatılır.
- `--crit` kırmızısı sadece gerçekten kritik şeyler için. Kırmızı buton yok; tehlikeli eylem butonu nötrdür, onay adımında kırmızı kenarlık alır.
- Kritik alarm **onaylanana kadar** yanıp söner (1 Hz, yumuşak opaklık geçişi). Onaylanınca sabit kalır. Başka hiçbir şey yanıp sönmez.
- İHA renkleri (iz/ikon) durum renkleriyle karışmamalı: mavi, camgöbeği, mor, pembe, açık yeşil-sarı tonlarından seç; saf kırmızı/turuncu/yeşil İHA rengi olamaz.
- Açık tema aynı token adlarıyla `:root[data-theme="light"]` altında tanımlanır.

## 3. Tipografi

- Arayüz metni: **Inter** (400, 500, 600). Gövde 13 px, etiket 11 px (büyük harf, `letter-spacing: 0.04em`), başlık 14-16 px.
- Sayısal telemetri ve koordinatlar: **JetBrains Mono** (Google Fonts), `font-variant-numeric: tabular-nums`. Değer değişirken genişlik oynamaz.
- Birim her zaman değerin yanında, daha soluk: `120` `m`. Ondalık hassasiyet sabit: irtifa 0 ondalık, hız 1 ondalık, koordinat 6 ondalık.
- Tamamı büyük harf sadece kısa etiketlerde (`İRTİFA`, `BATARYA`). Cümleler normal yazılır.

## 4. Yerleşim

```
┌──────────────────────────────────────────────────────────────┐
│ ÜST ŞERİT: OTONOM-C3 · operasyon adı · UTC/yerel saat ·      │
│            SİMÜLASYON · bağlantı · alarm rozeti               │
├────┬─────────────────────────────────────────────────────────┤
│ R  │                                         ┌──────────────┐ │
│ A  │ ┌ çekmece ┐                             │ alarm yığını │ │
│ Y  │ │ (340px) │          HARİTA             └──────────────┘ │
│    │ └─────────┘                                              │
│    │           ┌──── seçili İHA kartı (alt orta) ────┐        │
└────┴───────────┴─────────────────────────────────────┴────────┘
```

- 8 px ızgara; boşluklar 4/8/12/16/24.
- Köşe yarıçapı: 6 px (buton, giriş), 10 px (kart, çekmece).
- Panel arka planı `--bg-1` %92 opaklık + `backdrop-filter: blur(8px)`. Gölge çok hafif; ayrım kenarlıkla yapılır.
- Ekran genişliği 1366 px'te her şey sığmalı; 1920 px'te ferah görünmeli.

## 5. Bileşenler

### Üst şerit
Sol: ürün adı. Orta: aktif operasyon adı ve süresi (`ŞAFAK · T+00:14:32`), UTC ve yerel saat (mono). Sağ: `SİMÜLASYON` etiketi (sadece sim profili, kenarlıklı, turuncu metin), sunucu bağlantısı noktası, alarm rozeti (sayı; kritik varsa kırmızı dolgu).

### İHA listesi satırı
`● IHA-2  ▬  AUTO  98 m  22 m/s  %76  ⚠` tek satır. Durum noktası bağlantıyı, son sütun en yüksek aktif alarm seviyesini gösterir. Seçili satır sol kenarda 2 px `--accent` çizgi.

### Seçili İHA kartı
- Üst satır: İHA rengi şeridi, ad, mod rozeti, arm durumu (`ARMED` kırmızı kenarlıklı / `SAFE` gri).
- Telemetri kutucukları (mono): İRTİFA, HIZ, YÖN, BATARYA (çubuk; %30 altı turuncu, %15 altı kırmızı), GPS (fix + uydu), BAĞLANTI (yaş). Değer bayatsa kutucuk soluklaşır.
- **Mini uçuş göstergeleri**: yön şeridi (pusula bandı) ve irtifa/hız sayısal kutuları. Yapay ufuk eklenecekse sade, iki renkli (gök/yer gri tonları), dekorsuz.
- Görev ilerleme: `Şafak Operasyonu · 4/12` + ince çubuk.
- Komut sırası: ikon + kısa fiil. Birincil eylem (bağlama göre Havalan ya da Görev) `--accent` dolgulu; diğerleri hayalet buton.

### Alarm kartı
Sol kenarda seviye renginde 3 px şerit, başlık (`IHA-3 · Yasak bölge ihlali`), tek satır detay, süre (mono), "Onayla". Onaylanmamış kritik yanıp söner. En fazla 3 kart görünür; fazlası `+N`.

### Bildirim (toast)
Sağ alt, 4 sn, tek satır. Komut sonuçları: `PENDING` gri, `ACCEPTED` yeşil nokta, hata kırmızı nokta + sebep metni (kısaltılmadan).

### Onay kutusu
Panel içinde, eylemin hemen altında açılır (modal ve `window.confirm` yok). Metin eylemi ve hedefi söyler; butonlar: eylemin adı + "Vazgeç". Esc vazgeçer.

## 6. Harita sembolojisi

- İHA ikonları **MIL-STD-2525 / APP-6 tarzı**: dost unsurlar için mavi çerçeveli hava sembolü (milsymbol kütüphanesi kullanılabilir; jsDelivr'den sabit sürümle yüklenir). İsteğe bağlı: Katmanlar'da "Askerî semboloji / Basit ikon" seçimi.
- Sembolün yanında etiket bloğu (mono, küçük): `IHA-2 / 098m / 22` (ad / irtifa / hız). Yön, sembolden çıkan kısa bir hız vektörü çizgisiyle (uzunluk = 30 sn'lik yol) gösterilir. Bu vektör öngörülü yasak bölge tahminiyle aynı mantık.
- İzler: İHA renginde, zamanla soluklaşan çizgi.
- Bölgeler: kalıcı koyu kırmızı dolgu + kilit simgesi; geçici turuncu kesikli; görev mor; etkin olmayan gri kesikli. Otopilot sınırları ince siyah/beyaz kesikli.
- Rota ve görev: aktif bacak düz, gelecek bacaklar kesikli, tamamlanan bacaklar soluk. Yol noktaları numaralı küçük daireler.
- Koyu temada harita karoları soluk ve düşük kontrastlı olmalı (CSS filtre); haritadaki renkler semboloji ile yarışmamalı.

## 7. Etkileşim ve hareket

- Animasyon sadece durum geçişi için: 120-180 ms, `ease-out`. Kayan, zıplayan, parlayan efekt yok.
- Her etkileşimli öğenin görünür odak halkası var (`--accent`, 2 px).
- Klavye: `Esc` mod/çekmece kapat, `1-9` İHA seç, `F` filo, `G` görevler, `B` bölgeler, `A` alarmlar, `Space` seçili kritik alarmı onayla.
- Harita üzerindeki paneller tıklama ve kaydırmayı haritaya geçirmez.

## 8. Yapılmayacaklar

- Gradyan, neon parlama, cam efektinin abartısı, "bilim kurgu" süslemeleri, animasyonlu radar taraması.
- Emoji, karikatürize ikon. İkonlar tek renkli çizgi ikon (ör. Lucide), 16/20 px.
- Gerçek şirketlerin (Baykar, ASELSAN, HAVELSAN, Anduril, Palantir vb.) logo, marka adı, renk kimliği veya ekranlarının birebir kopyası. Bu ilkeler genel sektör pratiğidir; görünüm bize ait olmalı.
- Bilgi taşımayan renk. Aynı anda üçten fazla şeyin yanıp sönmesi (zaten sadece onaylanmamış kritik alarm yanıp söner).
- Metni kısaltıp anlamı kaybettirmek ("Err", "Rej"): hata ve sebep tam yazılır.

## 9. Kabul kontrol listesi (her arayüz değişikliğinde)

- [ ] Normal durumda ekranda yeşil/kırmızı/turuncu sadece durum noktalarında mı?
- [ ] Bayat veri soluk ve "son veri" yaşıyla mı gösteriliyor?
- [ ] Pasif her kontrol sebebini söylüyor mu?
- [ ] Tehlikeli her eylem açık metinli onay istiyor mu?
- [ ] 1366×768 ekranda harita en az %70 görünür mü?
- [ ] Koyu ve açık temada tüm metinler okunur kontrastta mı (en az 4.5:1)?
- [ ] Sayılar mono ve tabular mı, birimler yanında mı?
- [ ] Konsolda hata yok mu?
