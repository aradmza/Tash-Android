package ir.mza.tash;

import android.webkit.JavascriptInterface;
import android.widget.Toast;

/**
 * Billing bridge stub.
 * Call from web: TashBilling.purchase("pup_plan")
 * Full Poolakey integration will be added when dependency resolves.
 */
public class BillingBridge {

    private final MainActivity activity;

    public BillingBridge(MainActivity activity) {
        this.activity = activity;
    }

    @JavascriptInterface
    public void purchase(String sku) {
        activity.runOnUiThread(() -> {
            String market = BuildConfig.MARKET;
            Toast.makeText(activity, "Purchase requested for " + sku + " on " + market, Toast.LENGTH_SHORT).show();
        });
    }

    @JavascriptInterface
    public String getMarket() {
        return BuildConfig.MARKET;
    }

    public void disconnect() {
        // no-op for now
    }
}
