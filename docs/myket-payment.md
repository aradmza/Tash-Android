# پرداخت مایکت در tashweb.ir

اپ اندروید (نسخه مایکت) روی صفحه‌های `https://tashweb.ir` یک شیء به اسم `window.TashPay` می‌سازد.
سایت با آن خرید را شروع می‌کند و نتیجه را می‌گیرد. خارج از اپ (مرورگر معمولی) `window.TashPay` وجود ندارد.

## محصولات

مایکت اشتراک ندارد؛ همه محصولات باید در پنل مایکت **مصرف‌شدنی (inapp)** باشند و تاریخ انقضای پریمیوم را سرور سایت نگه دارد.

| SKU | قیمت | چه چیزی به کاربر داده شود |
| --- | --- | --- |
| `premium-1m` | ۱,۰۰۰,۰۰۰ ریال | ۳۰ روز پریمیوم |
| `premium-3m` | ۲,۷۰۰,۰۰۰ ریال | ۹۰ روز پریمیوم |
| `premium-12m` | ۹,۰۰۰,۰۰۰ ریال | ۳۶۵ روز پریمیوم |
| `store-60` | ۶۰۰,۰۰۰ ریال | ۶۰,۰۰۰ اعتبار فروشگاه |
| `store-100` | ۱,۰۰۰,۰۰۰ ریال | ۱۰۰,۰۰۰ اعتبار فروشگاه |

## جریان خرید

1. سایت `TashPay.purchase(sku, payload)` را صدا می‌زند. `payload` را شناسه کاربر یا شماره سفارش بگذارید (حداکثر ۵۱۲ کاراکتر).
2. صفحه پرداخت مایکت باز می‌شود و نتیجه به سایت برمی‌گردد.
3. سایت `purchase.sku`، `purchase.token` و `purchase.payload` را به سرور خودش می‌فرستد.
4. سرور با API مایکت خرید را صحت‌سنجی می‌کند، توکن را ذخیره می‌کند (هر توکن فقط یک‌بار) و پریمیوم/اعتبار را می‌دهد.
5. بعد از جواب موفق سرور، سایت `TashPay.consume(token)` را صدا می‌زند تا کاربر بتواند دوباره همان محصول را بخرد.

اگر وسط کار اپ بسته شد یا اینترنت قطع شد، خرید مصرف‌نشده می‌ماند. بعد از ورود کاربر `TashPay.purchases()` را صدا بزنید و هر خرید را مثل مرحله ۳ تا ۵ تمام کنید.

## کد سمت سایت (JavaScript)

```js
function whenTashPay() {
  return new Promise(function (resolve) {
    if (window.TashPay) return resolve(window.TashPay);
    window.addEventListener('tashpay-ready', function () { resolve(window.TashPay); }, { once: true });
    setTimeout(function () { resolve(window.TashPay || null); }, 3000);
  });
}

async function finishPurchase(pay, purchase) {
  // سرور خودتان: صحت‌سنجی + دادن پریمیوم/اعتبار
  const res = await fetch('/api/myket/verify', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    credentials: 'include',
    body: JSON.stringify({ sku: purchase.sku, token: purchase.token, payload: purchase.payload })
  });
  const data = await res.json();
  if (data.ok) await pay.consume(purchase.token);
  return data;
}

async function buy(sku) {
  const pay = await whenTashPay();
  if (!pay || !pay.available()) { alert('پرداخت فقط در اپ مایکت تش فعال است'); return; }
  const r = await pay.purchase(sku, String(window.CURRENT_USER_ID));
  if (r.ok) return finishPurchase(pay, r.purchase);
  if (r.error === 'cancelled') return;                 // کاربر منصرف شد
  if (r.error === 'already_owned') return restore();   // خرید قبلی هنوز مصرف نشده
  alert('پرداخت انجام نشد');
}

// بعد از ورود کاربر صدا بزنید
async function restore() {
  const pay = await whenTashPay();
  if (!pay || !pay.available()) return;
  const r = await pay.purchases();
  if (!r.ok) return;
  for (const p of r.purchases) await finishPurchase(pay, p);
}

// قیمت‌ها از پنل مایکت (اختیاری)
// const { products } = await TashPay.products(['premium-1m', 'premium-3m', 'premium-12m', 'store-60', 'store-100']);
```

خطاهای ممکن در `r.error`: `cancelled`، `already_owned`، `not_owned`، `item_unavailable`، `unavailable`، `verification_failed`، `invalid_sku`، `not_supported` (نسخه بازار)، `failed`.

## کد سمت سرور (نمونه PHP)

`X-Access-Token` را از تنظیمات پنل توسعه‌دهنده مایکت بگیرید و **فقط روی سرور** (متغیر محیطی) نگه دارید؛ هرگز در اپ یا مخزن نگذارید.

```php
<?php
// POST /api/myket/verify   body: {sku, token, payload}
const PACKAGE = 'ir.mza.tash';
const GRANTS = [
  'premium-1m'  => ['premium_days' => 30],
  'premium-3m'  => ['premium_days' => 90],
  'premium-12m' => ['premium_days' => 365],
  'store-60'    => ['credit' => 60000],
  'store-100'   => ['credit' => 100000],
];

$userId = current_user_id();                     // از سشن خودتان
$in = json_decode(file_get_contents('php://input'), true);
$sku = $in['sku'] ?? '';  $token = $in['token'] ?? '';
if (!$userId || !isset(GRANTS[$sku]) || $token === '') { echo json_encode(['ok' => false]); exit; }

// همین توکن قبلاً داده شده؟ (ستون token را UNIQUE کنید)
if (purchase_token_exists($token)) { echo json_encode(['ok' => true, 'already' => true]); exit; }

$ch = curl_init('https://developer.myket.ir/api/partners/applications/' . PACKAGE . "/purchases/products/$sku/verify");
curl_setopt_array($ch, [
  CURLOPT_POST => true,
  CURLOPT_RETURNTRANSFER => true,
  CURLOPT_TIMEOUT => 15,
  CURLOPT_HTTPHEADER => ['X-Access-Token: ' . getenv('MYKET_ACCESS_TOKEN'), 'Content-Type: application/json'],
  CURLOPT_POSTFIELDS => json_encode(['tokenId' => $token]),
]);
$body = curl_exec($ch);
$status = curl_getinfo($ch, CURLINFO_HTTP_CODE);
curl_close($ch);
$r = json_decode($body, true);

// purchaseState 0 = موفق؛ payload باید همان کاربر باشد
if ($status !== 200 || ($r['purchaseState'] ?? 1) !== 0 || (string)($r['developerPayload'] ?? '') !== (string)$userId) {
  echo json_encode(['ok' => false]); exit;
}

save_purchase_token($token, $userId, $sku, $r['purchaseTime'] ?? null);   // داخل تراکنش، همراه با دادن امتیاز
grant($userId, GRANTS[$sku]);   // پریمیوم: از max(الان، انقضای فعلی) N روز اضافه کنید
echo json_encode(['ok' => true]);
```

مستندات: [صحت‌سنجی خرید](https://myket.ir/docs/technical/services/purchase-validation/) · [مصرف خرید از سرور](https://myket.ir/docs/technical/services/consume-purchase/)
