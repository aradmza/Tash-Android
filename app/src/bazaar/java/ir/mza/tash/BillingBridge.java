package ir.mza.tash;

import android.webkit.JavascriptInterface;
import android.widget.Toast;

/**
 * نسخه بازار: درگاه هنوز پیاده نشده. همان API نسخه مایکت را دارد
 * تا کد وب (TashBilling.purchase / getMarket) در هر دو نسخه یکسان بماند.
 */
public class BillingBridge {

    private final MainActivity activity;

    public BillingBridge(MainActivity activity) {
        this.activity = activity;
    }

    @JavascriptInterface
    public void purchase(String sku) {
        activity.runOnUiThread(() ->
                Toast.makeText(activity, R.string.billing_soon, Toast.LENGTH_SHORT).show());
    }

    @JavascriptInterface
    public String getMarket() {
        return BuildConfig.MARKET;
    }

    public void disconnect() {
    }
}
