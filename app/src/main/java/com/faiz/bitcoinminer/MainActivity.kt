package com.faiz.bitcoinminer

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle

private val Bg = Color(0xFF07090F)
private val Surface = Color(0xFF11151F)
private val Gold = Color(0xFFE7B75A)
private val GoldDim = Color(0xFF2A2214)
private val Green = Color(0xFF5CD6A0)
private val Red = Color(0xFFF07C7C)
private val Muted = Color(0xFF9AA4B5)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val viewModel: MinerViewModel = ViewModelProvider(this)[MinerViewModel::class.java]
        setContent { MinerScreen(viewModel, this) }
    }
}

@Composable
private fun MinerScreen(vm: MinerViewModel, activity: ComponentActivity) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val active = ui.stats.status == MinerStatus.MINING ||
        ui.stats.status == MinerStatus.CONNECTING ||
        ui.stats.status == MinerStatus.AUTHORIZING ||
        ui.stats.status == MinerStatus.RECONNECTING

    DisposableEffect(active) {
        if (active) {
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose { activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }

    MaterialTheme(colorScheme = androidx.compose.material3.darkColorScheme(
        primary = Gold,
        onPrimary = Color(0xFF141006),
        background = Bg,
        onBackground = Color.White,
        surface = Surface,
        onSurface = Color.White
    )) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(Bg)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .background(Brush.linearGradient(listOf(Gold, Color(0xFF8A6220))), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Text("₿", color = Color(0xFF141006), fontSize = 26.sp, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text("Faiz Bitcoin Miner", color = Color.White, fontSize = 21.sp, fontWeight = FontWeight.Bold)
                    Text("Created by Faiz • Real SHA-256 CPU Miner", color = Gold, fontSize = 12.sp)
                }
                StatusPill(ui.stats.status)
            }

            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = Surface),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(18.dp)) {
                    Text("LIVE HASHRATE", color = Muted, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp)
                    Text(
                        MinerEngine.formatRate(ui.stats.hashRate),
                        color = Gold,
                        fontSize = 40.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(ui.stats.lastMessage, color = Muted, fontSize = 12.sp)
                    Spacer(Modifier.height(12.dp))
                    StatsGrid(ui.stats)
                }
            }

            Card(
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = GoldDim.copy(alpha = 0.55f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, Gold.copy(alpha = 0.25f), RoundedCornerShape(18.dp))
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text("HONEST REALITY CHECK", color = Gold, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    Text(
                        "This is a real Stratum CPU miner — it computes actual SHA-256d headers and submits real shares. " +
                            "Pools assign phone CPUs difficulty 16k–262k (billions of hashes per share), while ASICs do ~200 TH/s, " +
                            "so expected earnings ≈ 0 BTC. It will warm the battery; use for learning / pool testing, not profit.",
                        color = Color(0xFFE5D9BE), fontSize = 12.sp, lineHeight = 17.sp
                    )
                    Text(
                        "Illustrative estimate at ~1,200 EH/s network: %.12f BTC/day (~0)".format(
                            vm.estimatedBtcPerDay(ui.stats.hashRate)
                        ),
                        color = Gold, fontSize = 11.sp, fontFamily = FontFamily.Monospace
                    )
                }
            }

            Card(
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = Surface),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("POOL & WORKER", color = Gold, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(
                            "F2Pool" to "stratum+tcp://btc.f2pool.com:1314",
                            "ViaBTC" to "stratum+tcp://btc.viabtc.io:3333"
                        ).forEach { (label, url) ->
                            FilterChip(
                                selected = ui.pool == url,
                                onClick = { vm.setPool(url) },
                                label = { Text(label, fontSize = 12.sp) },
                                colors = FilterChipDefaults.filterChipColors(
                                    containerColor = Color(0xFF1A2030),
                                    labelColor = Color.White,
                                    selectedContainerColor = GoldDim,
                                    selectedLabelColor = Gold
                                )
                            )
                        }
                    }
                    OutlinedTextField(
                        value = ui.pool,
                        onValueChange = vm::setPool,
                        label = { Text("Stratum pool (stratum+tcp://host:port)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = ui.username,
                        onValueChange = vm::setUsername,
                        label = { Text("BTC address or pool worker (address.worker)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = ui.password,
                        onValueChange = vm::setPassword,
                        label = { Text("Pool password (usually x)") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("CPU threads", color = Color.White, fontSize = 13.sp, modifier = Modifier.weight(1f))
                        OutlinedButton(onClick = { vm.setThreads(ui.threads - 1) }, enabled = ui.threads > 1) { Text("−") }
                        Spacer(Modifier.width(8.dp))
                        Text("${ui.threads}", color = Gold, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.width(8.dp))
                        OutlinedButton(onClick = { vm.setThreads(ui.threads + 1) }, enabled = ui.threads < 4) { Text("+") }
                    }
                }
            }

            Button(
                onClick = { if (active) vm.stop() else vm.start() },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp),
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (active) Red else Gold,
                    contentColor = if (active) Color.White else Color(0xFF141006)
                )
            ) {
                Icon(
                    imageVector = if (active) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                    contentDescription = null
                )
                Spacer(Modifier.width(8.dp))
                Text(if (active) "STOP MINING" else "START MINING", fontSize = 16.sp, fontWeight = FontWeight.Bold)
            }

            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = Surface),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(14.dp)) {
                    Text("ACTIVITY LOG", color = Gold, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                    Spacer(Modifier.height(8.dp))
                    if (ui.stats.logs.isEmpty()) {
                        Text("No activity yet.", color = Muted, fontSize = 12.sp)
                    } else {
                        ui.stats.logs.forEach {
                            Text(it, color = Color(0xFFCFD6E2), fontSize = 11.sp, fontFamily = FontFamily.Monospace, lineHeight = 16.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusPill(status: MinerStatus) {
    val color = when (status) {
        MinerStatus.MINING -> Green
        MinerStatus.ERROR -> Red
        MinerStatus.STOPPED -> Muted
        else -> Gold
    }
    Row(
        modifier = Modifier
            .background(color.copy(alpha = 0.14f), RoundedCornerShape(20.dp))
            .border(1.dp, color.copy(alpha = 0.4f), RoundedCornerShape(20.dp))
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(7.dp).background(color, CircleShape))
        Spacer(Modifier.width(6.dp))
        Text(status.label, color = color, fontSize = 11.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun StatsGrid(stats: MinerStats) {
    val items = listOf(
        "Total hashes" to MinerEngine.formatHashes(stats.totalHashes),
        "Shares accepted" to "${stats.accepted}",
        "Shares rejected" to "${stats.rejected}",
        "Best share diff" to MinerEngine.formatNumber(stats.bestShareDifficulty),
        "Pool difficulty" to MinerEngine.formatNumber(stats.poolDifficulty),
        "Avg time / share" to MinerEngine.formatDuration(stats.secondsPerShare),
        "Uptime" to MinerEngine.formatUptime(stats.uptimeSeconds)
    )
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        items.chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                row.forEach { (label, value) ->
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .background(Color(0xFF171C28), RoundedCornerShape(12.dp))
                            .padding(11.dp)
                    ) {
                        Text(label, color = Muted, fontSize = 10.sp)
                        Text(value, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}
