package ir.mza.tash;

import android.webkit.JavascriptInterface;
import android.webkit.WebView;
import android.widget.Toast;

/**
 * Bazaar build: payment is not implemented yet. It exposes the same JavaScript API as the
 * Myket build, so the site's code is identical; every call answers {ok:false, error:"not_supported"}.
 */
public class BillingBridge {

    private final MainActivity activity;
    private final WebView webView;

    public BillingBridge(MainActivity activity, WebView webView) {
        this.activity = activity;
        this.webView = webView;
    }

    @JavascriptInterface
    public boolean isAvailable() {
        return false;
    }

    @JavascriptInterface
    public String getMarket() {
        return BuildConfig.MARKET;
    }

    @JavascriptInterface
    public void purchase(String sku) {
        activity.runOnUiThread(() ->
                Toast.makeText(activity, R.string.billing_soon, Toast.LENGTH_SHORT).show());
    }

    @JavascriptInterface
    public void startPurchase(String requestId, String sku, String payload) {
        notSupported("purchase", requestId);
    }

    @JavascriptInterface
    public void getPurchases(String requestId) {
        notSupported("purchases", requestId);
    }

    @JavascriptInterface
    public void getProducts(String requestId, String skusJson) {
        notSupported("products", requestId);
    }

    @JavascriptInterface
    public void consume(String requestId, String token) {
        notSupported("consume", requestId);
    }

    public void disconnect() {
    }

    private void notSupported(String type, String requestId) {
        BillingWeb.send(activity, webView,
                BillingWeb.error(type, requestId, "not_supported", "Payment is not available in this build yet", 0));
    }
}
