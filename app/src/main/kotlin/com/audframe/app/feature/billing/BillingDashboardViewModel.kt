package com.audframe.app.feature.billing

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.audframe.core.data.db.CostLedgerEntryEntity
import com.audframe.core.data.db.AudFrameDatabase
import com.audframe.core.data.db.EntityMappers.toDomain
import com.audframe.core.data.settings.AiSettingsStore
import com.audframe.core.data.settings.StoredAiSettings
import com.audframe.core.domain.pipeline.CostBucket
import com.audframe.core.domain.pipeline.CostLedgerAggregator
import com.audframe.core.domain.pipeline.CostLedgerReport
import com.audframe.core.domain.pipeline.PreFlightPricing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Clock
import java.time.ZoneId

/** Time window selector of the billing dashboard. */
enum class BillingRange { THIS_MONTH, ALL;

    /** Half-open `[fromEpochMs, toEpochMs)` window in the device zone. */
    fun window(clock: Clock, zone: ZoneId = clock.zone): BillingWindow = when (this) {
        THIS_MONTH -> {
            val now = clock.instant().atZone(zone)
            val monthStart = now.toLocalDate().withDayOfMonth(1)
            BillingWindow(
                fromEpochMs = monthStart.atStartOfDay(zone).toInstant().toEpochMilli(),
                toEpochMs = monthStart.plusMonths(1).atStartOfDay(zone).toInstant().toEpochMilli(),
            )
        }
        ALL -> BillingWindow(0L, Long.MAX_VALUE)
    }
}

/** Inclusive lower / exclusive upper epoch bound, matching `CostLedgerDao.observeInRange`. */
data class BillingWindow(val fromEpochMs: Long, val toEpochMs: Long)

private val EMPTY_REPORT = CostLedgerReport(
    asr = CostBucket.EMPTY,
    vision = CostBucket.EMPTY,
    llm = CostBucket.EMPTY,
    total = CostBucket.EMPTY,
    sessions = emptyList(),
    usdToCnyRate = PreFlightPricing.DEFAULT_USD_TO_CNY_RATE,
)

data class BillingUiState(
    val range: BillingRange = BillingRange.THIS_MONTH,
    val report: CostLedgerReport = EMPTY_REPORT,
    val usdToCnyRate: Double = PreFlightPricing.DEFAULT_USD_TO_CNY_RATE,
    /** `null` = untouched (the field shows the persisted rate); any string, including an empty one, is a live edit. */
    val rateDraft: String? = null,
    val skipPreFlightCostCheck: Boolean = false,
    val isLoading: Boolean = true,
) {
    val isEmpty: Boolean get() = !isLoading && report.total.callCount == 0
}

sealed interface BillingUiEvent {
    data class SelectRange(val range: BillingRange) : BillingUiEvent
    data class UpdateRate(val value: String) : BillingUiEvent
    data object SaveRate : BillingUiEvent
    data class SetSkipPreFlightCostCheck(val skip: Boolean) : BillingUiEvent
}

/** Narrow persistence surface so the ViewModel stays JVM-unit-testable without Room/DataStore. */
interface BillingDataSource {
    fun observeAllLedger(): Flow<List<CostLedgerEntryEntity>>
    fun observeLedgerInRange(fromEpochMs: Long, toEpochMs: Long): Flow<List<CostLedgerEntryEntity>>
    fun observeSessionTitles(): Flow<Map<String, String>>
    fun observeSettings(): Flow<StoredAiSettings>
    suspend fun setSkipPreFlightCostCheck(skip: Boolean)
    suspend fun setUsdToCnyRate(rate: Double)
}

/**
 * MVI ViewModel for the "Settings & Billing" dashboard. Pure aggregation lives in
 * [CostLedgerAggregator]; this class only routes the selected time window into the right DAO query
 * and persists the two non-sensitive billing preferences.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BillingDashboardViewModel(
    private val dataSource: BillingDataSource,
    private val clock: Clock = Clock.systemDefaultZone(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    /** Injected in tests so launched writes share the TestScope scheduler; production uses viewModelScope. */
    private val externalScope: CoroutineScope? = null,
) : ViewModel() {

    private fun launch(block: suspend CoroutineScope.() -> Unit): Job {
        val scope = externalScope ?: viewModelScope
        return scope.launch { block() }
    }

    private val range = MutableStateFlow(BillingRange.THIS_MONTH)
    private val _uiState = MutableStateFlow(BillingUiState())
    val uiState: StateFlow<BillingUiState> = _uiState.asStateFlow()

    init {
        launch {
            combine(
                range.flatMapLatest { selected ->
                    val window = selected.window(clock)
                    if (selected == BillingRange.ALL) dataSource.observeAllLedger()
                    else dataSource.observeLedgerInRange(window.fromEpochMs, window.toEpochMs)
                },
                dataSource.observeSessionTitles(),
                dataSource.observeSettings(),
            ) { entries, titles, settings ->
                val rate = settings.safeUsdToCnyRate
                BillingUiState(
                    range = range.value,
                    report = CostLedgerAggregator.aggregate(
                        entries = entries.map { it.toDomain() },
                        sessionTitles = titles,
                        usdToCnyRate = rate,
                    ),
                    usdToCnyRate = rate,
                    rateDraft = _uiState.value.rateDraft,
                    skipPreFlightCostCheck = settings.skipPreFlightCostCheck,
                    isLoading = false,
                )
            }.collect { newState -> _uiState.update { newState } }
        }
    }

    fun onEvent(event: BillingUiEvent) {
        when (event) {
            is BillingUiEvent.SelectRange -> range.value = event.range
            is BillingUiEvent.UpdateRate -> _uiState.update { it.copy(rateDraft = event.value) }
            BillingUiEvent.SaveRate -> {
                val draft = _uiState.value.rateDraft ?: return
                val parsed = draft.trim().toDoubleOrNull()
                if (parsed == null || !parsed.isFinite() || parsed <= 0.0) {
                    // Keep the invalid draft on screen so the red hint stays visible; the persisted
                    // rate is never overwritten with garbage.
                    return
                }
                _uiState.update { it.copy(rateDraft = null) }
                launch {
                    try {
                        dataSource.setUsdToCnyRate(parsed)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // The persisted rate stays authoritative; the dashboard keeps rendering it.
                    }
                }
            }
            is BillingUiEvent.SetSkipPreFlightCostCheck -> launch {
                try {
                    dataSource.setSkipPreFlightCostCheck(event.skip)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Settings flow re-emits the stored value; nothing else to roll back.
                }
            }
        }
    }
}

/** Production bridge over [AudFrameDatabase] + [AiSettingsStore]; no DI framework. */
class DefaultBillingDataSource(
    private val database: AudFrameDatabase,
    private val settingsStore: AiSettingsStore,
) : BillingDataSource {
    override fun observeAllLedger(): Flow<List<CostLedgerEntryEntity>> = database.costLedgerDao().observeAll()
    override fun observeLedgerInRange(fromEpochMs: Long, toEpochMs: Long): Flow<List<CostLedgerEntryEntity>> =
        database.costLedgerDao().observeInRange(fromEpochMs, toEpochMs)
    override fun observeSessionTitles(): Flow<Map<String, String>> =
        database.sessionDao().observeAll().map { list -> list.associate { it.id to it.title } }
    override fun observeSettings(): Flow<StoredAiSettings> = settingsStore.observeSettings()
    override suspend fun setSkipPreFlightCostCheck(skip: Boolean) = settingsStore.setSkipPreFlightCostCheck(skip)
    override suspend fun setUsdToCnyRate(rate: Double) = settingsStore.setUsdToCnyRate(rate)
}

/** Manual `ViewModelProvider.Factory`; no Hilt/Dagger. */
class BillingDashboardViewModelFactory(
    private val dataSource: BillingDataSource,
    private val clock: Clock = Clock.systemDefaultZone(),
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T = BillingDashboardViewModel(dataSource, clock) as T
}
