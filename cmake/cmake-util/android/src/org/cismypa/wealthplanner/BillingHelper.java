package org.cismypa.wealthplanner;

import android.app.Activity;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.android.billingclient.api.AcknowledgePurchaseParams;
import com.android.billingclient.api.BillingClient;
import com.android.billingclient.api.BillingClientStateListener;
import com.android.billingclient.api.BillingFlowParams;
import com.android.billingclient.api.BillingResult;
import com.android.billingclient.api.PendingPurchasesParams;
import com.android.billingclient.api.ProductDetails;
import com.android.billingclient.api.Purchase;
import com.android.billingclient.api.PurchasesUpdatedListener;
import com.android.billingclient.api.QueryProductDetailsParams;
import com.android.billingclient.api.QueryPurchasesParams;

import java.util.Collections;
import java.util.List;

public class BillingHelper implements PurchasesUpdatedListener {
    private static final String TAG = "BillingHelper";
    private static final String PRODUCT_ID = "remove_ads";
    private static final int ACKNOWLEDGEMENT_RETRY_LIMIT = 3;
    private static final long ACKNOWLEDGEMENT_RETRY_DELAY_MS = 2_000L;

    private static BillingHelper instance;
    private BillingClient billingClient;
    private Activity activity;
    private ProductDetails removeAdsProduct;
    private boolean connectionInProgress;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    public static void initialize(Context context) {
        if (!(context instanceof Activity)) {
            Log.e(TAG, "Context is not an Activity");
            return;
        }
        Activity currentActivity = (Activity) context;
        currentActivity.runOnUiThread(() -> {
            if (instance == null) {
                instance = new BillingHelper();
            }
            instance.activity = currentActivity;
            instance.connect();
        });
    }

    private void connect() {
        if (billingClient == null) {
            billingClient = BillingClient.newBuilder(activity)
                    .setListener(this)
                    .enablePendingPurchases(
                            PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
                    .enableAutoServiceReconnection()
                    .build();
        }
        if (billingClient.isReady()) {
            queryExistingPurchases();
            return;
        }
        if (connectionInProgress) return;
        connectionInProgress = true;

        billingClient.startConnection(new BillingClientStateListener() {
            @Override
            public void onBillingSetupFinished(BillingResult result) {
                connectionInProgress = false;
                if (result.getResponseCode() == BillingClient.BillingResponseCode.OK) {
                    Log.d(TAG, "Billing client connected");
                    queryExistingPurchases();
                } else {
                    Log.w(TAG, "Billing setup failed: " + result.getDebugMessage());
                }
            }

            @Override
            public void onBillingServiceDisconnected() {
                connectionInProgress = false;
                Log.w(TAG, "Billing service disconnected");
                removeAdsProduct = null;
            }
        });
    }

    private void queryExistingPurchases() {
        QueryPurchasesParams params = QueryPurchasesParams.newBuilder()
                .setProductType(BillingClient.ProductType.INAPP)
                .build();

        billingClient.queryPurchasesAsync(params, (result, purchases) -> {
            if (result.getResponseCode() == BillingClient.BillingResponseCode.OK) {
                for (Purchase purchase : purchases) {
                    if (purchase.getProducts().contains(PRODUCT_ID)
                            && purchase.getPurchaseState() == Purchase.PurchaseState.PURCHASED) {
                        Log.d(TAG, "Existing remove_ads purchase found");
                        acknowledgePurchase(purchase);
                        return;
                    }
                }
            }
        });
    }

    public static void launchPurchaseFlow(Context context) {
        if (!(context instanceof Activity)) {
            nativeOnPurchaseResult(false);
            return;
        }
        Activity currentActivity = (Activity) context;
        currentActivity.runOnUiThread(() -> {
            if (instance == null) {
                instance = new BillingHelper();
            }
            instance.activity = currentActivity;
            instance.launchPurchaseFlow();
        });
    }

    private void launchPurchaseFlow() {
        if (billingClient == null || !billingClient.isReady()) {
            Log.w(TAG, "Billing client not ready, reconnecting");
            connect();
            nativeOnPurchaseResult(false);
            return;
        }

        QueryProductDetailsParams queryParams = QueryProductDetailsParams.newBuilder()
                .setProductList(Collections.singletonList(
                        QueryProductDetailsParams.Product.newBuilder()
                                .setProductId(PRODUCT_ID)
                                .setProductType(BillingClient.ProductType.INAPP)
                                .build()))
                .build();

        billingClient.queryProductDetailsAsync(queryParams, (result, queryProductDetailsResult) -> {
            List<ProductDetails> productDetailsList = queryProductDetailsResult.getProductDetailsList();
            if (result.getResponseCode() != BillingClient.BillingResponseCode.OK
                    || productDetailsList == null
                    || productDetailsList.isEmpty()) {
                Log.e(TAG, "Failed to query product details: " + result.getDebugMessage());
                nativeOnPurchaseResult(false);
                return;
            }

            removeAdsProduct = productDetailsList.get(0);
            BillingFlowParams.ProductDetailsParams productDetailsParams =
                    productDetailsParamsFor(removeAdsProduct);

            BillingFlowParams flowParams = BillingFlowParams.newBuilder()
                    .setProductDetailsParamsList(Collections.singletonList(productDetailsParams))
                    .build();

            activity.runOnUiThread(() -> {
                BillingResult flowResult = billingClient.launchBillingFlow(
                        activity, flowParams);
                if (flowResult.getResponseCode() != BillingClient.BillingResponseCode.OK) {
                    Log.e(TAG, "Launch billing flow failed: " + flowResult.getDebugMessage());
                    nativeOnPurchaseResult(false);
                }
            });
        });
    }

    private static BillingFlowParams.ProductDetailsParams productDetailsParamsFor(
            ProductDetails productDetails) {
        String offerToken = null;
        List<ProductDetails.OneTimePurchaseOfferDetails> offerList =
                productDetails.getOneTimePurchaseOfferDetailsList();
        if (offerList != null && !offerList.isEmpty()) {
            offerToken = offerList.get(0).getOfferToken();
        } else {
            ProductDetails.OneTimePurchaseOfferDetails legacyOffer =
                    productDetails.getOneTimePurchaseOfferDetails();
            if (legacyOffer != null) {
                offerToken = legacyOffer.getOfferToken();
            }
        }

        BillingFlowParams.ProductDetailsParams.Builder builder =
                BillingFlowParams.ProductDetailsParams.newBuilder()
                        .setProductDetails(productDetails);
        if (offerToken != null && !offerToken.isEmpty()) {
            builder.setOfferToken(offerToken);
        }
        return builder.build();
    }

    @Override
    public void onPurchasesUpdated(BillingResult result, List<Purchase> purchases) {
        if (result.getResponseCode() == BillingClient.BillingResponseCode.OK && purchases != null) {
            for (Purchase purchase : purchases) {
                if (purchase.getProducts().contains(PRODUCT_ID)
                        && purchase.getPurchaseState() == Purchase.PurchaseState.PURCHASED) {
                    acknowledgePurchase(purchase);
                    return;
                }
            }
        } else if (result.getResponseCode() == BillingClient.BillingResponseCode.USER_CANCELED) {
            Log.d(TAG, "User cancelled purchase");
        } else {
            Log.w(TAG, "Purchase failed: " + result.getDebugMessage());
        }
        nativeOnPurchaseResult(false);
    }

    private void acknowledgePurchase(Purchase purchase) {
        if (purchase.isAcknowledged()) {
            nativeOnPurchaseResult(true);
            return;
        }
        acknowledgePurchase(purchase, 0);
    }

    private void acknowledgePurchase(Purchase purchase, int retryCount) {
        AcknowledgePurchaseParams params = AcknowledgePurchaseParams.newBuilder()
                .setPurchaseToken(purchase.getPurchaseToken())
                .build();

        billingClient.acknowledgePurchase(params, result -> {
            if (result.getResponseCode() == BillingClient.BillingResponseCode.OK) {
                Log.d(TAG, "Purchase acknowledged");
                nativeOnPurchaseResult(true);
            } else {
                Log.w(TAG, "Acknowledge failed: " + result.getDebugMessage());
                if (retryCount < ACKNOWLEDGEMENT_RETRY_LIMIT) {
                    long delayMs = ACKNOWLEDGEMENT_RETRY_DELAY_MS << retryCount;
                    mainHandler.postDelayed(() -> acknowledgePurchase(purchase, retryCount + 1), delayMs);
                } else {
                    // A later purchase query retries without persisting an unacknowledged entitlement.
                    nativeOnPurchaseResult(false);
                }
            }
        });
    }

    private static native void nativeOnPurchaseResult(boolean success);
}
