package ir.mza.tash;

import android.webkit.JavascriptInterface;
import android.webkit.WebView;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import ir.myket.billingclient.IabHelper;
import ir.myket.billingclient.util.IabResult;
import ir.myket.billingclient.util.Inventory;
import ir.myket.billingclient.util.Purchase;
import ir.myket.billingclient.util.SkuDetails;

/**
 * Myket in-app billing for tashweb.ir (Bazaar has a stub with the same API in src/bazaar).
 *
 * Myket has no subscriptions, so every product (premium-1m/3m/12m, store-60/100) is a
 * consumable "inapp" product. The purchase is NOT consumed here: the site sends the token to
 * its server, the server verifies it with Myket and grants it, then the site calls
 * TashPay.consume(token). Unconsumed purchases come back from TashPay.purchases().
 *
 * Billing calls run one at a time (the Myket library allows only one async call at once).
 */
public class BillingBridge {

    private static final Pattern SKU = Pattern.compile("[A-Za-z0-9._-]{1,100}");
    private static final int MAX_PAYLOAD = 512;

    private interface Done {
        void run();
    }

    private interface Op {
        void run(Done done);
    }

    private interface SetupCallback {
        void onResult(boolean ok, String message);
    }

    private final MainActivity activity;
    private final WebView webView;
    private final ArrayDeque<Op> queue = new ArrayDeque<>();
    private final Map<String, Purchase> owned = new HashMap<>();
    private IabHelper helper;
    private boolean setupDone;
    private boolean busy;
    private boolean disposed;

    public BillingBridge(MainActivity activity, WebView webView) {
        this.activity = activity;
        this.webView = webView;
        String key = BuildConfig.IAB_PUBLIC_KEY;
        if (key != null && !key.isEmpty() && !key.contains("PUT_YOUR")) {
            helper = new IabHelper(activity, key);
            helper.enableDebugLogging(BuildConfig.DEBUG, "TashBilling");
            // Connect early so the first purchase opens quickly.
            enqueue(done -> ensureSetup((ok, msg) -> done.run()));
        }
    }

    // ---------- JavaScript API ----------

    @JavascriptInterface
    public boolean isAvailable() {
        return helper != null;
    }

    @JavascriptInterface
    public String getMarket() {
        return BuildConfig.MARKET;
    }

    /** Old call kept for compatibility: TashBilling.purchase("premium-1m"). */
    @JavascriptInterface
    public void purchase(String sku) {
        startPurchase("", sku, "");
    }

    @JavascriptInterface
    public void startPurchase(String requestId, String sku, String payload) {
        if (sku == null || !SKU.matcher(sku).matches()) {
            send(BillingWeb.error("purchase", requestId, "invalid_sku", "Unknown product id", 0));
            return;
        }
        final String extra = payload == null ? "" : payload;
        if (extra.length() > MAX_PAYLOAD) {
            send(BillingWeb.error("purchase", requestId, "payload_too_long", "payload max " + MAX_PAYLOAD, 0));
            return;
        }
        enqueueFromWeb(done -> {
            if (helper == null) {
                send(BillingWeb.error("purchase", requestId, "unavailable", "Myket billing is not configured", 0));
                done.run();
                return;
            }
            // launchPurchaseFlow connects by itself and shows Myket's own screen when Myket is missing.
            try {
                helper.launchPurchaseFlow(activity, sku, (result, purchase) -> activity.runOnUiThread(() -> {
                    if (result.isSuccess() && purchase != null) {
                        owned.put(purchase.getToken(), purchase);
                        JSONObject d = BillingWeb.result("purchase", requestId);
                        put(d, "ok", true);
                        put(d, "purchase", toJson(purchase));
                        send(d);
                    } else {
                        markDisconnectedIfNeeded(result);
                        send(BillingWeb.error("purchase", requestId, errorName(result),
                                result.getMessage(), result.getResponse()));
                    }
                    done.run();
                }), extra);
            } catch (Exception e) {
                setupDone = false;
                send(BillingWeb.error("purchase", requestId, "failed", e.getMessage(), 0));
                done.run();
            }
        });
    }

    /** Unconsumed purchases: use at app start / after login to finish interrupted purchases. */
    @JavascriptInterface
    public void getPurchases(String requestId) {
        enqueueFromWeb(done -> queryInventory(false, null, (result, inv) -> {
            if (!result.isSuccess() || inv == null) {
                send(BillingWeb.error("purchases", requestId, errorName(result), result.getMessage(), result.getResponse()));
                done.run();
                return;
            }
            JSONArray list = new JSONArray();
            for (Purchase p : inv.getAllPurchases()) {
                owned.put(p.getToken(), p);
                list.put(toJson(p));
            }
            JSONObject d = BillingWeb.result("purchases", requestId);
            put(d, "ok", true);
            put(d, "purchases", list);
            send(d);
            done.run();
        }));
    }

    /** Title and price as set in the Myket panel. skusJson: ["premium-1m","store-60"] */
    @JavascriptInterface
    public void getProducts(String requestId, String skusJson) {
        final List<String> skus = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(skusJson == null ? "[]" : skusJson);
            for (int i = 0; i < arr.length(); i++) {
                String s = arr.optString(i, "");
                if (SKU.matcher(s).matches()) skus.add(s);
            }
        } catch (JSONException ignored) {
        }
        if (skus.isEmpty()) {
            send(BillingWeb.error("products", requestId, "invalid_sku", "Pass a list of product ids", 0));
            return;
        }
        enqueueFromWeb(done -> queryInventory(true, skus, (result, inv) -> {
            if (!result.isSuccess() || inv == null) {
                send(BillingWeb.error("products", requestId, errorName(result), result.getMessage(), result.getResponse()));
                done.run();
                return;
            }
            JSONArray list = new JSONArray();
            for (String s : skus) {
                SkuDetails sd = inv.getSkuDetails(s);
                if (sd == null) continue;
                JSONObject o = new JSONObject();
                put(o, "sku", sd.getSku());
                put(o, "title", sd.getTitle());
                put(o, "price", sd.getPrice());
                put(o, "description", sd.getDescription());
                list.put(o);
            }
            JSONObject d = BillingWeb.result("products", requestId);
            put(d, "ok", true);
            put(d, "products", list);
            send(d);
            done.run();
        }));
    }

    /** Call only after your server has verified and granted the purchase. */
    @JavascriptInterface
    public void consume(String requestId, String token) {
        if (token == null || token.isEmpty()) {
            send(BillingWeb.error("consume", requestId, "invalid_token", "Missing purchase token", 0));
            return;
        }
        enqueueFromWeb(done -> {
            Purchase known = owned.get(token);
            if (known != null) {
                doConsume(requestId, known, done);
                return;
            }
            queryInventory(false, null, (result, inv) -> {
                Purchase found = null;
                if (result.isSuccess() && inv != null) {
                    for (Purchase p : inv.getAllPurchases()) {
                        owned.put(p.getToken(), p);
                        if (token.equals(p.getToken())) found = p;
                    }
                }
                if (found == null) {
                    send(BillingWeb.error("consume", requestId,
                            result.isSuccess() ? "not_owned" : errorName(result),
                            result.isSuccess() ? "No unconsumed purchase with this token" : result.getMessage(),
                            result.getResponse()));
                    done.run();
                } else {
                    doConsume(requestId, found, done);
                }
            });
        });
    }

    public void disconnect() {
        disposed = true;
        queue.clear();
        if (helper != null) {
            try {
                helper.dispose();
            } catch (Exception ignored) {
            }
            helper = null;
        }
    }

    // ---------- internals (UI thread) ----------

    private void doConsume(String requestId, Purchase purchase, Done done) {
        ensureSetup((ok, msg) -> {
            if (!ok) {
                send(BillingWeb.error("consume", requestId, "unavailable", msg, 0));
                done.run();
                return;
            }
            try {
                helper.consumeAsync(purchase, (p, result) -> activity.runOnUiThread(() -> {
                    if (result.isSuccess()) {
                        owned.remove(purchase.getToken());
                        JSONObject d = BillingWeb.result("consume", requestId);
                        put(d, "ok", true);
                        put(d, "token", purchase.getToken());
                        put(d, "sku", purchase.getSku());
                        send(d);
                    } else {
                        markDisconnectedIfNeeded(result);
                        if (result.getResponse() == IabHelper.BILLING_RESPONSE_RESULT_ITEM_NOT_OWNED) {
                            owned.remove(purchase.getToken());
                        }
                        send(BillingWeb.error("consume", requestId, errorName(result), result.getMessage(), result.getResponse()));
                    }
                    done.run();
                }));
            } catch (Exception e) {
                setupDone = false;
                send(BillingWeb.error("consume", requestId, "failed", e.getMessage(), 0));
                done.run();
            }
        });
    }

    private void queryInventory(boolean details, List<String> skus, IabHelper.QueryInventoryFinishedListener l) {
        ensureSetup((ok, msg) -> {
            if (!ok) {
                l.onQueryInventoryFinished(new IabResult(IabHelper.BILLING_RESPONSE_RESULT_BILLING_UNAVAILABLE,
                        msg == null ? "Myket billing unavailable" : msg), null);
                return;
            }
            try {
                helper.queryInventoryAsync(details, skus, (result, inv) -> activity.runOnUiThread(() -> {
                    markDisconnectedIfNeeded(result);
                    l.onQueryInventoryFinished(result, inv);
                }));
            } catch (Exception e) {
                setupDone = false;
                l.onQueryInventoryFinished(new IabResult(IabHelper.IABHELPER_UNKNOWN_ERROR, String.valueOf(e.getMessage())), null);
            }
        });
    }

    private void ensureSetup(SetupCallback cb) {
        if (helper == null) {
            cb.onResult(false, "Myket billing is not configured");
            return;
        }
        if (setupDone) {
            cb.onResult(true, null);
            return;
        }
        final boolean[] answered = {false};
        try {
            helper.startSetup(result -> activity.runOnUiThread(() -> {
                if (answered[0]) return;
                answered[0] = true;
                setupDone = result.isSuccess();
                cb.onResult(setupDone, result.getMessage());
            }));
        } catch (Exception e) {
            if (!answered[0]) {
                answered[0] = true;
                cb.onResult(false, e.getMessage());
            }
        }
    }

    private void markDisconnectedIfNeeded(IabResult result) {
        int r = result.getResponse();
        if (r == IabHelper.IABHELPER_REMOTE_EXCEPTION || r == IabHelper.BILLING_RESPONSE_RESULT_BILLING_UNAVAILABLE) {
            setupDone = false;
        }
    }

    /** Calls coming from the page: ignored unless the page is on tashweb.ir. */
    private void enqueueFromWeb(Op op) {
        enqueue(done -> {
            if (!BillingWeb.isTrusted(webView.getUrl())) {
                done.run();
                return;
            }
            op.run(done);
        });
    }

    private void enqueue(Op op) {
        activity.runOnUiThread(() -> {
            if (disposed) return;
            queue.add(op);
            next();
        });
    }

    private void next() {
        if (busy || disposed || queue.isEmpty()) return;
        busy = true;
        Op op = queue.poll();
        final boolean[] finished = {false};
        Done done = () -> activity.runOnUiThread(() -> {
            if (finished[0]) return;
            finished[0] = true;
            busy = false;
            next();
        });
        try {
            op.run(done);
        } catch (Exception e) {
            done.run();
        }
    }

    private void send(JSONObject d) {
        if (!disposed) BillingWeb.send(activity, webView, d);
    }

    private static JSONObject toJson(Purchase p) {
        JSONObject o = new JSONObject();
        put(o, "sku", p.getSku());
        put(o, "token", p.getToken());
        put(o, "orderId", p.getOrderId());
        put(o, "purchaseTime", p.getPurchaseTime());
        put(o, "purchaseState", p.getPurchaseState());
        put(o, "payload", p.getDeveloperPayload());
        put(o, "packageName", p.getPackageName());
        put(o, "purchaseData", p.getOriginalJson());
        put(o, "signature", p.getSignature());
        return o;
    }

    private static String errorName(IabResult r) {
        switch (r.getResponse()) {
            case IabHelper.BILLING_RESPONSE_RESULT_USER_CANCELED:
            case IabHelper.IABHELPER_USER_CANCELLED:
                return "cancelled";
            case IabHelper.BILLING_RESPONSE_RESULT_ITEM_ALREADY_OWNED:
                return "already_owned";
            case IabHelper.BILLING_RESPONSE_RESULT_ITEM_NOT_OWNED:
                return "not_owned";
            case IabHelper.BILLING_RESPONSE_RESULT_ITEM_UNAVAILABLE:
                return "item_unavailable";
            case IabHelper.BILLING_RESPONSE_RESULT_BILLING_UNAVAILABLE:
                return "unavailable";
            case IabHelper.IABHELPER_VERIFICATION_FAILED:
                return "verification_failed";
            default:
                return "failed";
        }
    }

    private static void put(JSONObject o, String k, Object v) {
        try {
            o.put(k, v == null ? JSONObject.NULL : v);
        } catch (JSONException ignored) {
        }
    }
}
