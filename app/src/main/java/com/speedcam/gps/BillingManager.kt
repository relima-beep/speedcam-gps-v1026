package com.speedcam.gps

import android.app.Activity
import android.content.Context
import com.android.billingclient.api.AcknowledgePurchaseParams
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.PurchasesUpdatedListener
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams

/**
 * Google Play Billing för SpeedCam Pro (v10.35): engångsköp av produkten
 * [ProLogic.PRODUCT_ID]. Köpet verifieras mot Play vid varje start och
 * resultatet cachas lokalt, så Pro fungerar offline efter köp.
 *
 * Ärligt om läget: riktig betalning fungerar först när Oleg har ett
 * Google Play-utvecklarkonto, har skapat produkten "speedcam_pro" i
 * Play Console och appen är uppladdad signerad (se docs/PRO.md). Fram
 * till dess svarar Play att produkten inte finns, och appen säger det
 * rakt ut i stället för att låtsas att köpet gick igenom. Testupplåsning
 * för utveckling hanteras separat i MainActivity/ProLogic.
 */
class BillingManager(
    context: Context,
    private val onPurchasedChanged: (Boolean) -> Unit,
) : PurchasesUpdatedListener {

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private var billingClient: BillingClient? = null
    private var productDetails: ProductDetails? = null
    private var connecting = false

    /** Sant när produktfrågan till Play har besvarats (även med "finns inte"). */
    private var productQueryDone = false

    /** Senast kända pris från Play, t.ex. "49,00 kr". Null tills Play svarat. */
    var formattedPrice: String? = null
        private set

    /** Cachat köp: sant efter verifierat köp, även offline. */
    fun isPurchasedCached(): Boolean = prefs.getBoolean(KEY_PURCHASED, false)

    private fun setPurchasedCache(purchased: Boolean) {
        val previous = isPurchasedCached()
        prefs.edit().putBoolean(KEY_PURCHASED, purchased).apply()
        if (previous != purchased) onPurchasedChanged(purchased)
    }

    /**
     * Ansluter till Play och verifierar köp + hämtar pris. Säker att
     * anropa flera gånger. Om anslutningen brutits (Play-tjänsten dog,
     * uppdaterades osv.) återansluter nästa anrop – tidigare returnerade
     * start() direkt när en klient fanns, så köp/återställ var döda till
     * appomstart efter en disconnect (v10.36).
     */
    fun start() {
        val existing = billingClient
        if (existing != null && (existing.isReady || connecting)) return
        val client = existing ?: BillingClient.newBuilder(appContext)
            .setListener(this)
            .enablePendingPurchases(
                PendingPurchasesParams.newBuilder()
                    .enableOneTimeProducts()
                    .build()
            )
            .build()
            .also { billingClient = it }
        connecting = true
        client.startConnection(object : BillingClientStateListener {
            override fun onBillingSetupFinished(result: BillingResult) {
                connecting = false
                if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                    queryPurchases { _, _ -> }
                    queryProductDetails()
                }
                // Misslyckad anslutning (t.ex. ingen Play-butik): behåll
                // cachen och låt appen fungera som gratis/testläge.
                // Nästa start()/köp/återställ försöker igen.
            }

            override fun onBillingServiceDisconnected() {
                connecting = false
                // Cachen gäller under tiden; nästa start() återansluter.
            }
        })
    }

    fun close() {
        runCatching { billingClient?.endConnection() }
        billingClient = null
        connecting = false
        productDetails = null
        productQueryDone = false
    }

    private fun queryProductDetails() {
        val client = billingClient ?: return
        val params = QueryProductDetailsParams.newBuilder()
            .setProductList(
                listOf(
                    QueryProductDetailsParams.Product.newBuilder()
                        .setProductId(ProLogic.PRODUCT_ID)
                        .setProductType(BillingClient.ProductType.INAPP)
                        .build()
                )
            )
            .build()
        runCatching {
            client.queryProductDetailsAsync(params) { result, detailsList ->
                productQueryDone = true
                if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                    productDetails = detailsList.firstOrNull()
                    formattedPrice =
                        productDetails?.oneTimePurchaseOfferDetails?.formattedPrice
                }
            }
        }
    }

    /**
     * Frågar Play om befintliga köp och uppdaterar cachen.
     * Callback: (proAktiv, felmeddelande eller null).
     */
    fun queryPurchases(onResult: (Boolean, String?) -> Unit) {
        val client = billingClient
        if (client == null || !client.isReady) {
            onResult(isPurchasedCached(), LanguageStore.tr(appContext, "Google Play är inte ansluten ännu"))
            return
        }
        val params = QueryPurchasesParams.newBuilder()
            .setProductType(BillingClient.ProductType.INAPP)
            .build()
        runCatching {
            client.queryPurchasesAsync(params) { result, purchases ->
                if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                    val owned = handlePurchases(purchases)
                    onResult(owned, null)
                } else {
                    onResult(
                        isPurchasedCached(),
                        "Kunde inte kontrollera köp hos Google Play (${result.debugMessage})",
                    )
                }
            }
        }.onFailure {
            onResult(isPurchasedCached(), LanguageStore.tr(appContext, "Kunde inte kontrollera köp hos Google Play"))
        }
    }

    /** Återställ köp: samma kontroll som vid start, med tydligt svar. */
    fun restorePurchases(onResult: (Boolean, String?) -> Unit) {
        // Återanslut om tjänsten brutits; queryPurchases svarar ärligt
        // om anslutningen inte hunnit bli klar än.
        start()
        queryPurchases(onResult)
    }

    /**
     * Startar Play-köpflödet. [onError] anropas med svensk förklaring om
     * flödet inte kan starta (t.ex. produkten finns inte i Play Console
     * ännu). Själva köpresultatet kommer via [onPurchasesUpdated].
     */
    fun launchPurchase(activity: Activity, onError: (String) -> Unit) {
        val client = billingClient
        if (client == null || !client.isReady) {
            start()
            onError(LanguageStore.tr(appContext, "Google Play är inte ansluten ännu – försök igen om en stund"))
            return
        }
        val details = productDetails
        if (details == null) {
            queryProductDetails()
            // Skilj på "frågan har inte besvarats än" och "produkten
            // finns verkligen inte" – annars får användaren fel besked
            // vid en långsam Play-anslutning.
            onError(
                if (productQueryDone) {
                    "Pro-produkten hittades inte hos Google Play ännu. " +
                        "Den måste skapas i Play Console först (se docs/PRO.md)."
                } else {
                    LanguageStore.tr(appContext, "Hämtar Pro-priset från Google Play – försök igen om en stund")
                }
            )
            return
        }
        val flowParams = BillingFlowParams.newBuilder()
            .setProductDetailsParamsList(
                listOf(
                    BillingFlowParams.ProductDetailsParams.newBuilder()
                        .setProductDetails(details)
                        .build()
                )
            )
            .build()
        val result = runCatching { client.launchBillingFlow(activity, flowParams) }
            .getOrNull()
        if (result == null ||
            result.responseCode != BillingClient.BillingResponseCode.OK
        ) {
            onError(LanguageStore.tr(appContext, "Köpflödet kunde inte starta hos Google Play"))
        }
    }

    override fun onPurchasesUpdated(result: BillingResult, purchases: List<Purchase>?) {
        when (result.responseCode) {
            BillingClient.BillingResponseCode.OK -> {
                if (!purchases.isNullOrEmpty()) handlePurchases(purchases)
            }
            BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED -> {
                // Redan köpt (t.ex. på annan enhet): verifiera och lås upp.
                queryPurchases { _, _ -> }
            }
            // USER_CANCELED och övriga: ingen ändring, cachen står kvar.
            else -> Unit
        }
    }

    /**
     * Tolkar köplistan: Pro bara för betalda (PURCHASED) köp av rätt
     * produkt. Väntande köp (PENDING) låser inte upp förrän de betalts.
     * Obekräftade köp bekräftas, annars återbetalar Play automatiskt.
     * Returnerar om Pro är aktivt efteråt.
     */
    private fun handlePurchases(purchases: List<Purchase>): Boolean {
        val proPurchase = purchases.firstOrNull { purchase ->
            ProLogic.PRODUCT_ID in purchase.products &&
                purchase.purchaseState == Purchase.PurchaseState.PURCHASED
        }
        if (proPurchase != null && !proPurchase.isAcknowledged) {
            val params = AcknowledgePurchaseParams.newBuilder()
                .setPurchaseToken(proPurchase.purchaseToken)
                .build()
            runCatching { billingClient?.acknowledgePurchase(params) { } }
        }
        val owned = proPurchase != null
        setPurchasedCache(owned)
        return owned
    }

    private companion object {
        const val PREFS_NAME = "pro_entitlement"
        const val KEY_PURCHASED = "purchased"
    }
}
