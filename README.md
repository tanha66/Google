<div dir="rtl">

# رهگذر (Rahgozar)

یک کلاینت VPN اندرویدی متن‌باز که کانفیگ‌های خود را **مستقیم از گیت‌هاب** می‌خواند و ترافیک
دستگاه را از طریق هستهٔ [sing-box](https://github.com/SagerNet/sing-box) عبور می‌دهد.

- منابع: فایل خام گیت‌هاب، صفحهٔ مخزن (`github.com/user/repo`)، لینک سابسکریپشن معمولی و Base64
- رابط کاربری دوزبانه (فارسی/انگلیسی) و راست‌به‌چپ
- DNS از داخل تونل هدایت و hijack می‌شود (بدون نشتی)؛ کوئری‌ها به‌صورت DoH از پروکسی
  رد می‌شوند و نام خود سرور با حل‌کنندهٔ دستگاه روی شبکهٔ فیزیکی پیدا می‌شود
- **انتخاب بر اساس کشور**: سرورها بر اساس پرچم/کد کشور گروه‌بندی می‌شوند؛ روی پرچم
  بزن، برنامه خودش بهترین سرور آن کشور را انتخاب و وصل می‌کند
- **منابع مقاوم**: دانلود با چند آینهٔ جایگزین (jsDelivr، gitmirror، githack، ghproxy) و
  دانلود تکه‌تکه با تلاش مجدد، برای شبکه‌هایی که اتصال طولانی را قطع می‌کنند
- **پروتکل‌ها**: `VLESS`/Reality، `VMess`، `Trojan`، `Shadowsocks` (و ۲۰۲۲)، `Hysteria2`،
  `Hysteria`، `TUIC`، `AnyTLS`
- **تست سرعت داخل برنامه**: هر کانفیگ واقعاً از طریق پروکسی خودش آزمایش می‌شود
  (تأخیر + سرعت دانلود) و فقط سرورهای سالم و سریع در صدر فهرست می‌آیند
- **شروع آسان**: در اولین اجرا فهرست سرورها خودکار دانلود و چند سرور تست می‌شود؛ دکمهٔ
  «دریافت سرورها» در صفحهٔ اصلی و کلید «فقط سرورهای سالم» در تب سرورها کار را ساده می‌کند
- **اتصال هوشمند**: اگر سروری انتخاب نکرده باشید برنامه خودش بهترین سرور تست‌شده را
  برمی‌دارد و اگر تونل قطع شود، خودکار روی سرور بعدی می‌رود
- بدون تبلیغ، بدون آنالیتیکس، بدون سرور واسط

> این برنامه هیچ سروری ندارد و ترافیک شما را جمع نمی‌کند. هر سروری که انتخاب می‌کنید
> می‌تواند ترافیک شما را ببیند؛ فقط به کانفیگ‌هایی اعتماد کنید که منبعش را می‌شناسید.

## ساخت APK

هستهٔ sing-box به‌صورت کتابخانهٔ بومی (`libbox.aar`) کامپایل می‌شود و داخل مخزن نگه داشته
نمی‌شود. دو راه دارید:

**۱) گیت‌هاب اکشنز (ساده‌ترین):** پس از push، ورک‌فلوی `Build` ابتدا هسته را می‌سازد و بعد
APK را. در بخش *Artifacts* و زیر نام `rahgozar-apk` یک APK برای هر معماری پردازنده هست؛
برای تقریباً همهٔ گوشی‌های امروزی فایل `-arm64-v8a-` را بردار. اگر فایل یک‌تکه (universal)
می‌خواهی، `scripts/build-apk.sh` با `-Puniversal=true` نسخهٔ یونیورسال هم می‌سازد.

**۲) ساخت محلی:** به Go 1.26+، JDK 17، Android SDK و NDK r28 نیاز دارید:

```bash
export ANDROID_HOME=~/Android/Sdk
export ANDROID_NDK_HOME=$ANDROID_HOME/ndk/28.0.13004108
export JAVA_HOME=/path/to/jdk-17

./scripts/build-apk.sh         # می‌سازد: app/build/outputs/apk/debug/app-debug.apk
```

اگر خودتان هسته را جدا می‌سازید:

```bash
./scripts/build-libbox.sh      # app/libs/libbox.aar
```

نسخهٔ هسته با متغیر محیطی `SING_BOX_VERSION` (پیش‌فرض `v1.14.10`) و نسخهٔ gomobile با
`GOMOBILE_VERSION` (پیش‌فرض `v0.1.13`) قابل تغییر است.

## استفاده

1. تب **منابع**: یکی از لیست‌های عمومی از پیش تنظیم‌شده را روشن بگذارید یا لینک خودتان را
   اضافه کنید، سپس «به‌روزرسانی همه» را بزنید.
2. تب **سرورها**: «تست سرعت» را بزنید. برنامه برای هر کانفیگ یک نمونهٔ موقت هسته با
   ورودی SOCKS بالا می‌آورد، تأخیر اولین بایت و سرعت دانلود را اندازه می‌گیرد و کانفیگ‌های
   ناموفق را کنار می‌گذارد. با کلید «فقط سرورهای سالم» فهرست را کوتاه کنید.
   (تست هنگام اتصال ممکن نیست، چون هسته در اختیار تونل است.)
3. تب **خانه**: دکمهٔ دایره‌ای را بزنید و اجازهٔ VPN را بدهید. اگر سروری انتخاب نکرده باشید،
   برنامه خودش بهترین سرور را انتخاب می‌کند.

تنظیمات مهم: عبور IPv6، DNS از طریق پروکسی، مسیریابی مستقیم آدرس‌های محلی، «اجازهٔ عبور»،
و بخش «اتصال هوشمند» (انتخاب/تعویض خودکار سرور و تست خودکار بعد از به‌روزرسانی منابع).

## ساختار پروژه

```
app/src/main/java/ir/rahgozar/vpn/
├── core/      پوستهٔ libbox: Setup، PlatformInterface، مانیتور اینترفیس پیش‌فرض، tun
├── data/      مدل‌ها و ذخیره‌سازی (Profile، Source، Store)
├── net/       دریافت سابسکریپشن، نرمال‌سازی لینک گیت‌هاب، پارس لینک‌های اشتراک
├── config/    تولید کانفیگ JSON برای sing-box
├── service/   VpnService + CommandServer + نوتیفیکیشن + وضعیت
└── ui/        Compose (خانه، سرورها، منابع، تنظیمات)
```

جزئیات بیشتر در [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md).

## مجوز

کد این برنامه تحت **GPL-3.0-or-later** منتشر می‌شود، چون هستهٔ sing-box که به آن لینک می‌شود
GPL-3.0 است. فایل [`LICENSE`](LICENSE) را ببینید.

</div>

---

# Rahgozar (English)

An open-source Android VPN client that reads its configuration **straight from GitHub** and
tunnels traffic through the [sing-box](https://github.com/SagerNet/sing-box) core.

- Sources: raw GitHub files, repository pages (`github.com/user/repo`), plain and
  base64 subscription links
- Country view: servers are grouped by flag/ISO code, tapping a flag connects to the best
  server of that country
- Resilient downloading: mirror fallbacks (jsDelivr, gitmirror, githack, ghproxy) and ranged
  retries for networks that cut long connections
- Protocols: VLESS/Reality, VMess, Trojan, Shadowsocks (incl. 2022), Hysteria2, Hysteria,
  TUIC and AnyTLS
- Built-in speed tester: every configuration is measured for real through its own proxy
  (latency and download rate), so only working, fast servers float to the top
- Easy start: the first launch downloads the server lists and measures a batch by itself,
  the home screen has a "download servers" button, and the server tab can hide failures
- Smart connect: with nothing selected the app uses the best measured server, and when the
  tunnel dies it moves to the next working configuration by itself
- Bilingual UI (Persian/English, RTL aware), DNS hijacked inside the tunnel and sent as
  DoH through the proxy (the proxy's own name is resolved by the device on the physical
  network), no ads, no analytics, no middlebox servers

## Build

The native core (`libbox.aar`) is **not** committed. Either let the GitHub Actions workflow
build everything (`rahgozar-apk` artifact holds one APK per CPU architecture — pick
`arm64-v8a` unless you know better), or build locally:

```bash
export ANDROID_HOME=~/Android/Sdk
export ANDROID_NDK_HOME=$ANDROID_HOME/ndk/28.0.13004108
export JAVA_HOME=/path/to/jdk-17
./scripts/build-apk.sh
```

Requires Go 1.26+, JDK 17, Android SDK and NDK r28. `SING_BOX_VERSION` (default `v1.14.10`)
and `GOMOBILE_VERSION` (default `v0.1.13`) are configurable.

## How it works

Open the **Servers** tab: the servers are grouped by country flags. Tap a flag and the app
either connects to the best server already measured for that country, or measures a few of
its servers first and then connects. "Speed test" measures the whole list, "Show the full
list" reveals the individual servers.


1. `LinkParser` turns a share link into a sing-box outbound.
2. `ConfigBuilder` wraps it in a full configuration: tun inbound, DNS hijacked from the
   tun and resolved through the proxy, `auto_detect_interface` so the proxy's own sockets
   stay outside the tunnel.
3. `RahgozarVpnService` creates the VpnService tunnel, starts libbox's `CommandServer` and
   hands over the configuration through `startOrReloadService`.
4. `AndroidPlatform` implements libbox's `PlatformInterface`: it establishes the tun
   device, protects sockets and reports the default network interface.

## License

**GPL-3.0-or-later** — required by the linked sing-box core. See [`LICENSE`](LICENSE).
