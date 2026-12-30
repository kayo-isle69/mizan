package com.mizan.overlay

/**
 * Live spot price fetcher for the floating chat head & background price-trigger watcher.
 * Delegates to MarketDataRepository so Gold (XAUT), Crypto, Materials (Silver/Platinum/Oil),
 * and Stocks all share the same resilient multi-provider failover (zero paid API keys required).
 */
class PriceFetcher(
    finnhubKeyProvider: () -> String,
) {
    private val marketRepo = MarketDataRepository(finnhubKeyProvider)

    fun fetchPrice(item: TickerItem): Double? = marketRepo.fetchSpotPrice(item)
}
