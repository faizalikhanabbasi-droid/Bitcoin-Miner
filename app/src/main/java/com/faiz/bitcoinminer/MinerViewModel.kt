package com.faiz.bitcoinminer

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class MinerUiState(
    val pool: String = "stratum+tcp://btc.f2pool.com:1314",
    val username: String = "",
    val password: String = "x",
    val threads: Int = 2,
    val stats: MinerStats = MinerStats()
)

class MinerViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("faiz_miner_prefs", Context.MODE_PRIVATE)
    private val _ui = MutableStateFlow(
        MinerUiState(
            pool = prefs.getString("pool", "stratum+tcp://btc.f2pool.com:1314") ?: "stratum+tcp://btc.f2pool.com:1314",
            username = prefs.getString("username", "").orEmpty(),
            password = prefs.getString("password", "x") ?: "x",
            threads = prefs.getInt("threads", 2).coerceIn(1, 4)
        )
    )
    val ui: StateFlow<MinerUiState> = _ui.asStateFlow()

    private var engine: MinerEngine? = null
    private var miningJob: Job? = null

    fun setPool(value: String) {
        _ui.update { it.copy(pool = value) }
        prefs.edit().putString("pool", value).apply()
    }

    fun setUsername(value: String) {
        _ui.update { it.copy(username = value.trim()) }
        prefs.edit().putString("username", value.trim()).apply()
    }

    fun setPassword(value: String) {
        _ui.update { it.copy(password = value) }
        prefs.edit().putString("password", value).apply()
    }

    fun setThreads(value: Int) {
        _ui.update { it.copy(threads = value.coerceIn(1, 4)) }
        prefs.edit().putInt("threads", value.coerceIn(1, 4)).apply()
    }

    fun start() {
        if (_ui.value.stats.status != MinerStatus.STOPPED && _ui.value.stats.status != MinerStatus.ERROR) return
        val state = _ui.value
        val validAddress = state.username.isNotBlank()
        if (!validAddress) {
            _ui.update {
                it.copy(stats = it.stats.copy(
                    status = MinerStatus.ERROR,
                    lastMessage = "Enter your BTC address or pool worker name first"
                ))
            }
            return
        }
        val config = MinerConfig(
            poolUrl = state.pool,
            username = state.username,
            password = state.password.ifBlank { "x" },
            threads = state.threads
        )
        miningJob?.cancel()
        engine = MinerEngine(config) { stats ->
            _ui.update { it.copy(stats = stats) }
        }
        miningJob = viewModelScope.launch {
            engine?.start()
        }
    }

    fun stop() {
        engine?.stop()
        engine = null
        miningJob?.cancel()
        miningJob = null
    }

    /** Transparent estimate based on visible assumptions — phone earnings round to ~0 BTC. */
    fun estimatedBtcPerDay(hashRate: Double): Double {
        val assumedNetworkHashRate = 1.2e18 // ~1,200 EH/s (illustrative 2026-scale assumption)
        val blockRewardBtc = 3.125
        val blocksPerDay = 144.0
        return hashRate * blockRewardBtc * blocksPerDay / assumedNetworkHashRate
    }

    override fun onCleared() {
        stop()
        super.onCleared()
    }
}
