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
 * Google Play Billing för SpeedCam Pro (v10.40): prenumeration
 * [ProLogic.PRODUCT_ID] med base plans monthly (89 kr/månad) och
 * yearly (700 kr/år). Ersätter engångsköpet från v10.35.
 *
 * Prenumerationen verifieras mot Play vid varje start och resultatet
 * cachas lokalt, så Pro fungerar offline mellan verifieringarna.
 * Play avgör vad som är aktivt: en uppsagd prenumeration gäller till
 * periodens slut och under grace period behålls Pro, medan hold/
 * utgången prenumeration inte returneras som köpt och då stängs Pro
 * av vid nästa verifiering. Väntande betalning (PENDING) låser aldrig
 * upp. Planbyte/avslut hanteras av Google Play via hantera-länken
 * (ProLogic.manageSubscriptionUrl), inte i appen.
 *
 * Ärligt om läget: riktig betalning fungerar först när Oleg har ett
 * Google Play-utvecklarkonto, har skapat prenumerationen med base
 * plans i Play Console och appen är uppladdad signerad (se
 * docs/PRO.md och docs/PLAY-CHECKLIST.md). Fram till dess svarar Play
 * att produkten inte finns, och appen säger det rakt ut i stället för
 * att låtsas att köpet gick igenom.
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

    /** Erbjudande per plan: pris + offerToken från Play. */
    private data class PlanOffer(val formattedPrice: String, val offerToken: String)

    private var planOffers: Map<ProLogic.BillingPlan, PlanOffer> = emptyMap()

    /** Senast kända månadspris från Play, t.ex. "89,00 kr". Null tills Play svarat. */
    val monthlyPrice: String?
        get() = planOffers[ProLogic.BillingPlan.MONTHLY]?.formattedPrice

    /** Senast kända årspris från Play, t.ex. "700,00 kr". Null tills Play svarat. */
    val yearlyPrice: String?
        get() = planOffers[ProLogic.BillingPlan.YEARLY]?.formattedPrice

    /** Cachat: sant efter verifierad aktiv prenumeration, även offline. */
    fun isPurchasedCached(): Boolean = prefs.getBoolean(KEY_PURCHASED, false)

    /**
     * Förnyas prenumerationen automatiskt, enligt senaste verifiering?
     * Null om det aldrig verifierats. False = uppsagd men gäller ännu
     * till periodens slut (Pro behålls tills Play slutar returnera den).
     */
    fun isAutoRenewingCached(): Boolean? =
        if (prefs.contains(KEY_AUTO_RENEWING)) {
            prefs.getBoolean(KEY_AUTO_RENEWING, false)
        } else {
            null
        }

    private fun setPurchasedCache(purchased: Boolean, autoRenewing: Boolean?) {
        val previous = isPurchasedCached()
        prefs.edit().apply {
            putBoolean(KEY_PURCHASED, purchased)
            if (autoRenewing != null) putBoolean(KEY_AUTO_RENEWING, autoRenewing)
            else remove(KEY_AUTO_RENEWING)
        }.apply()
        if (previous != purchased) onPurchasedChanged(purchased)
    }

    /**
     * Ansluter till Play och verifierar prenumeration + hämtar priser.
     * Säker att anropa flera gånger. Om anslutningen brutits
     * återansluter nästa anrop (v10.36-beteendet behålls).
     */
    fun start() {
        val existing = billingClient
        if (existing != null && (existing.isReady || connecting)) return
        val client = existing ?: BillingClient.newBuilder(appContext)
            .setListener(this)
            .enablePendingPurchases(
                PendingPurchasesParams.newBuilder()
                    .enableOneTimeProducts()
                    .enablePrepaidPlans()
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
                // cachen och låt appen fungera som gratisversion.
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
        planOffers = emptyMap()
        productQueryDone = false
    }

    private fun queryProductDetails() {
        val client = billingClient ?: return
        val params = QueryProductDetailsParams.newBuilder()
            .setProductList(
                listOf(
                    QueryProductDetailsParams.Product.newBuilder()
                        .setProductId(ProLogic.PRODUCT_ID)
                        .setProductType(BillingClient.ProductType.SUBS)
                        .build()
                )
            )
            .build()
        runCatching {
            client.queryProductDetailsAsync(params) { result, detailsList ->
                productQueryDone = true
                if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                    productDetails = detailsList.firstOrNull()
                    planOffers = parsePlanOffers(productDetails)
                }
            }
        }
    }

    /**
     * Plockar ut månads- och årserbjudandena ur Plays svar. Priset tas
     * från den återkommande prisfasen (inte en eventuell introfas), så
     * det som visas är ordinarie pris per period.
     */
    private fun parsePlanOffers(
        details: ProductDetails?,
    ): Map<ProLogic.BillingPlan, PlanOffer> {
        val offers = details?.subscriptionOfferDetails ?: return emptyMap()
        // Ren form för det testbara valet i ProLogic.selectOffer.
        val infos = offers.map { offer ->
            val phase = recurringPhase(offer)
            ProLogic.OfferInfo(
                basePlanId = offer.basePlanId,
                billingPeriod = phase?.billingPeriod ?: "",
                offerId = offer.offerId,
            )
        }
        val result = mutableMapOf<ProLogic.BillingPlan, PlanOffer>()
        for (plan in ProLogic.BillingPlan.entries) {
            val chosen = ProLogic.selectOffer(plan, infos) ?: continue
            val offer = offers[infos.indexOf(chosen)]
            val price = recurringPhase(offer)?.formattedPrice ?: continue
            result[plan] = PlanOffer(price, offer.offerToken)
        }
        return result
    }

    /** Den återkommande (ordinarie) prisfasen i ett erbjudande. */
    private fun recurringPhase(
        offer: ProductDetails.SubscriptionOfferDetails,
    ): ProductDetails.PricingPhase? {
        val phases = offer.pricingPhases.pricingPhaseList
        return phases.firstOrNull {
            it.recurrenceMode ==
                ProductDetails.RecurrenceMode.INFINITE_RECURRING
        } ?: phases.lastOrNull()
    }

    /**
     * Frågar Play om befintlig prenumeration och uppdaterar cachen.
     * Callback: (proAktiv, felmeddelande eller null).
     */
    fun queryPurchases(onResult: (Boolean, String?) -> Unit) {
        val client = billingClient
        if (client == null || !client.isReady) {
            onResult(isPurchasedCached(), LanguageStore.tr(appContext, "Google Play är inte ansluten ännu"))
            return
        }
        val params = QueryPurchasesParams.newBuilder()
            .setProductType(BillingClient.ProductType.SUBS)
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
        start()
        queryPurchases(onResult)
    }

    /**
     * Startar Play-prenumerationsflödet för vald [plan]. [onError]
     * anropas med förklaring om flödet inte kan starta (t.ex.
     * prenumerationen finns inte i Play Console ännu, eller en
     * prenumeration redan är aktiv – planbyte sker då i Google Play).
     * Själva resultatet kommer via [onPurchasesUpdated].
     */
    fun launchPurchase(
        activity: Activity,
        plan: ProLogic.BillingPlan,
        onError: (String) -> Unit,
    ) {
        val client = billingClient
        if (client == null || !client.isReady) {
            start()
            onError(LanguageStore.tr(appContext, "Google Play är inte ansluten ännu – försök igen om en stund"))
            return
        }
        if (isPurchasedCached()) {
            onError(
                LanguageStore.tr(
                    appContext,
                    "Du har redan SpeedCam Pro. Byt plan eller avsluta i Google Play.",
                )
            )
            return
        }
        val details = productDetails
        val offer = planOffers[plan]
        if (details == null || offer == null) {
            queryProductDetails()
            onError(
                if (productQueryDone) {
                    "Pro-prenumerationen hittades inte hos Google Play ännu. " +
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
                        .setOfferToken(offer.offerToken)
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
                queryPurchases { _, _ -> }
            }
            else -> Unit
        }
    }

    /**
     * Tolkar köplistan: Pro bara för betald (PURCHASED) prenumeration
     * av rätt produkt. Play returnerar den även under grace period och
     * efter uppsägning till periodens slut; hold/utgången returneras
     * inte som PURCHASED. Väntande betalning (PENDING) låser inte upp.
     * Obekräftade köp bekräftas, annars återbetalar Play automatiskt.
     */
    private fun handlePurchases(purchases: List<Purchase>): Boolean {
        val proPurchase = purchases.firstOrNull { purchase ->
            ProLogic.PRODUCT_ID in purchase.products &&
                ProLogic.subscriptionEntitled(
                    when (purchase.purchaseState) {
                        Purchase.PurchaseState.PURCHASED ->
                            ProLogic.PurchaseStateKind.PURCHASED
                        Purchase.PurchaseState.PENDING ->
                            ProLogic.PurchaseStateKind.PENDING
                        else -> ProLogic.PurchaseStateKind.UNSPECIFIED
                    }
                )
        }
        if (proPurchase != null && !proPurchase.isAcknowledged) {
            val params = AcknowledgePurchaseParams.newBuilder()
                .setPurchaseToken(proPurchase.purchaseToken)
                .build()
            runCatching { billingClient?.acknowledgePurchase(params) { } }
        }
        val owned = proPurchase != null
        setPurchasedCache(owned, proPurchase?.isAutoRenewing)
        return owned
    }

    private companion object {
        const val PREFS_NAME = "pro_entitlement"
        const val KEY_PURCHASED = "purchased"
        const val KEY_AUTO_RENEWING = "auto_renewing"
    }
}
