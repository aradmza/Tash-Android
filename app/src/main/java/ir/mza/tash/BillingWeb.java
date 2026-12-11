package ir.mza.tash;

import android.app.Activity;
import android.net.Uri;
import android.webkit.WebView;

import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.HashSet;
import java.util.Set;

/**
 * Shared glue between the native billing bridge (one per store flavor) and tashweb.ir.
 *
 * The site uses window.TashPay (Promise based):
 *   TashPay.available()                  -> true when the store's payment works in this build
 *   TashPay.market()                     -> "myket" | "bazaar"
 *   TashPay.purchase(sku, payload)       -> Promise<{ok, purchase | error}>
 *   TashPay.consume(token)               -> Promise<{ok, token, sku | error}>
 *   TashPay.purchases()                  -> Promise<{ok, purchases[] | error}>
 *   TashPay.products([sku, ...])         -> Promise<{ok, products[] | error}>
 * Every result is also fired as a "tash-billing" event on window.
 */
final class BillingWeb {

    private static final String HOST = "tashweb.ir";

    private BillingWeb() {
    }

    /** Payment results are only delivered to pages on tashweb.ir over https. */
    static boolean isTrusted(String url) {
        if (url == null) return false;
        try {
            Uri u = Uri.parse(url);
            String host = u.getHost() == null ? "" : u.getHost().toLowerCase();
            return "https".equalsIgnoreCase(u.getScheme())
                    && (host.equals(HOST) || host.endsWith("." + HOST));
        } catch (Exception e) {
            return false;
        }
    }

    static JSONObject result(String type, String requestId) {
        JSONObject d = new JSONObject();
        try {
            d.put("type", type);
            d.put("requestId", requestId == null ? "" : requestId);
            d.put("market", BuildConfig.MARKET);
        } catch (JSONException ignored) {
        }
        return d;
    }

    static JSONObject error(String type, String requestId, String error, String message, int code) {
        JSONObject d = result(type, requestId);
        try {
            d.put("ok", false);
            d.put("error", error);
            if (message != null) d.put("message", message);
            d.put("code", code);
        } catch (JSONException ignored) {
        }
        return d;
    }

    /** Hands a result to the page: resolves the TashPay promise and fires a "tash-billing" event. */
    static void send(Activity activity, WebView webView, JSONObject detail) {
        activity.runOnUiThread(() -> {
            if (webView == null || !isTrusted(webView.getUrl())) return;
            String json = detail.toString().replace("\u2028", "\\u2028").replace("\u2029", "\\u2029");
            webView.evaluateJavascript("(function(d){"
                    + "try{window.TashPay&&window.TashPay._resolve&&window.TashPay._resolve(d);}catch(e){}"
                    + "try{window.dispatchEvent(new CustomEvent('tash-billing',{detail:d}));}catch(e){}"
                    + "})(" + json + ");", null);
        });
    }

    /** Adds window.TashPay before the site's own scripts run (falls back to onPageFinished). */
    static boolean installDocumentStartScript(WebView webView) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return false;
        try {
            Set<String> origins = new HashSet<>();
            origins.add("https://" + HOST);
            origins.add("https://*." + HOST);
            WebViewCompat.addDocumentStartJavaScript(webView, SHIM, origins);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    static final String SHIM = "(function(){"
            + "if(window.TashPay||!window.TashBilling)return;"
            + "var n=0,p={};"
            + "function call(fn){return new Promise(function(res){"
            + "var id='r'+(++n)+'_'+Date.now();p[id]=res;"
            + "try{fn(id);}catch(e){delete p[id];res({ok:false,error:'bridge_error',message:String(e)});}"
            + "});}"
            + "window.TashPay={"
            + "available:function(){try{return TashBilling.isAvailable();}catch(e){return false;}},"
            + "market:function(){try{return TashBilling.getMarket();}catch(e){return '';}},"
            + "purchase:function(sku,payload){return call(function(id){TashBilling.startPurchase(id,String(sku||''),String(payload||''));});},"
            + "consume:function(token){return call(function(id){TashBilling.consume(id,String(token||''));});},"
            + "purchases:function(){return call(function(id){TashBilling.getPurchases(id);});},"
            + "products:function(skus){return call(function(id){TashBilling.getProducts(id,JSON.stringify(skus||[]));});},"
            + "_resolve:function(d){var f=d&&p[d.requestId];if(f){delete p[d.requestId];f(d);}}"
            + "};"
            + "try{window.dispatchEvent(new Event('tashpay-ready'));}catch(e){}"
            + "})();";
}
