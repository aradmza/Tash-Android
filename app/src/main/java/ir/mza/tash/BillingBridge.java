package ir.mza.tash;

import android.webkit.JavascriptInterface;
import android.widget.Toast;

import ir.myket.billingclient.IabHelper;
import ir.myket.billingclient.util.Purchase;

/**
 * Billing bridge for Myket (and future Bazaar).
 * Call from web: TashBilling.purchase("premium-1m")
 */
public class BillingBridge {

    private final MainActivity activity;
    private IabHelper mHelper;

    public BillingBridge(MainActivity activity) {
        this.activity = activity;
        init();
    }

    private void init() {
        if (!"myket".equals(BuildConfig.MARKET)) return;
        if (BuildConfig.IAB_PUBLIC_KEY == null || BuildConfig.IAB_PUBLIC_KEY.isEmpty()
                || BuildConfig.IAB_PUBLIC_KEY.contains("PUT_YOUR")) {
            return;
        }
        mHelper = new IabHelper(activity, BuildConfig.IAB_PUBLIC_KEY);
        mHelper.startSetup(result -> {
            if (!result.isSuccess()) {
                activity.runOnUiThread(() -> Toast.makeText(activity, "خطا اتصال مایکت", Toast.LENGTH_SHORT).show());
            }
        });
    }

    @JavascriptInterface
    public void purchase(String sku) {
        activity.runOnUiThread(() -> {
            if (!"myket".equals(BuildConfig.MARKET) || mHelper == null) {
                Toast.makeText(activity, "درگاه فقط برای مایکت", Toast.LENGTH_SHORT).show();
                return;
            }
            mHelper.launchPurchaseFlow(activity, sku, (result, purchase) -> {
                if (result.isSuccess() && purchase != null) {
                    activity.runOnUiThread(() -> {
                        Toast.makeText(activity, "خرید موفق: " + sku, Toast.LENGTH_LONG).show();
                        // TODO: notify backend / activate plan
                    });
                    // For time-limited plans treat as consumable
                    mHelper.consumeAsync(purchase, (p, res) -> {});
                } else {
                    activity.runOnUiThread(() -> Toast.makeText(activity, "خرید ناموفق", Toast.LENGTH_SHORT).show());
                }
            }, "tash_" + sku);
        });
    }

    @JavascriptInterface
    public String getMarket() {
        return BuildConfig.MARKET;
    }

    public void disconnect() {
        if (mHelper != null) {
            mHelper.dispose();
            mHelper = null;
        }
    }
}
