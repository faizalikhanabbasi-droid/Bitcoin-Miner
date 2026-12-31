package com.faiz.bitcoinminer

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.math.BigDecimal
import java.math.BigInteger
import java.math.RoundingMode
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max

enum class MinerStatus(val label: String) {
    STOPPED("Stopped"),
    CONNECTING("Connecting"),
    AUTHORIZING("Authorizing"),
    MINING("Mining"),
    RECONNECTING("Reconnecting"),
    ERROR("Error")
}

data class MinerConfig(
    val poolUrl: String,
    val username: String,
    val password: String,
    val threads: Int
)

data class MinerStats(
    val status: MinerStatus = MinerStatus.STOPPED,
    val hashRate: Double = 0.0,
    val totalHashes: Long = 0L,
    val accepted: Int = 0,
    val rejected: Int = 0,
    val bestShareDifficulty: Double = 0.0,
    val poolDifficulty: Double = 0.0,
    val secondsPerShare: Double = 0.0,
    val jobId: String = "—",
    val uptimeSeconds: Long = 0L,
    val lastMessage: String = "Ready to connect",
    val logs: List<String> = emptyList()
)

private data class MiningJob(
    val jobId: String,
    val coinbaseBase: String,
    val coinbaseTail: String,
    val merkleBranch: JSONArray,
    val versionHex: String,
    val prevHashHex: String,
    val nbitsHex: String,
    val ntimeHex: String,
    val networkTarget: BigInteger,
    val shareTarget: BigInteger
) {
    fun prefixFor(extraNonce2Hex: String): ByteArray {
        val coinbaseBytes = MinerEngine.hexToBytes(coinbaseBase + extraNonce2Hex + coinbaseTail)
        var merkle = MinerEngine.doubleSha256(coinbaseBytes)
        for (i in 0 until merkleBranch.length()) {
            merkle = MinerEngine.doubleSha256(merkle + MinerEngine.doubleSha256(MinerEngine.hexToBytes(merkleBranch.optString(i))))
        }
        val prefix = ByteArray(76)
        // Stratum sends version/ntime/nbits as big-endian hex of little-endian 32-bit words.
        MinerEngine.hexToBytes(versionHex).reversedArray().copyInto(prefix, 0, 0, 4)
        // Stratum prevhash is header order with each 4-byte word byte-swapped.
        MinerEngine.wordSwap32(MinerEngine.hexToBytes(prevHashHex)).copyInto(prefix, 4, 0, 32)
        // Merkle root from double-SHA256 is already in internal (header) byte order.
        merkle.copyInto(prefix, 36, 0, 32)
        MinerEngine.hexToBytes(ntimeHex).reversedArray().copyInto(prefix, 68, 0, 4)
        MinerEngine.hexToBytes(nbitsHex).reversedArray().copyInto(prefix, 72, 0, 4)
        return prefix
    }
}

/**
 * Real Bitcoin SHA-256d CPU miner speaking the Stratum protocol over TCP.
 * Computes actual block headers and submits valid shares to a mining pool.
 * Phone CPUs achieve only a few MH/s, so earnings are expected to be ~0 BTC;
 * this is a genuine, honest CPU miner / learning tool, not a profit promise.
 */
class MinerEngine(
    private val config: MinerConfig,
    private val onStats: (MinerStats) -> Unit
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val running = AtomicBoolean(false)
    private val socketLock = Any()
    private val writeLock = Any()
    private var socket: Socket? = null
    private var writer: OutputStreamWriter? = null
    private var connectionJob: Job? = null
    private var statsJob: Job? = null
    private val hashWorkers = mutableListOf<Job>()

    private val totalHashes = AtomicLong(0)
    private val nonceCounter = AtomicLong(0)
    private val extraNonce2Counter = AtomicLong(1)
    private val accepted = AtomicLong(0)
    private val rejected = AtomicLong(0)
    private val bestShare = AtomicLong(0)
    private val messageId = AtomicLong(10)
    private val startedAt = AtomicLong(0)

    @Volatile private var status = MinerStatus.STOPPED
    @Volatile private var lastMessage = "Ready to connect"
    @Volatile private var currentJob: MiningJob? = null
    @Volatile private var extranonce1 = ""
    @Volatile private var extranonce2Size = 4
    @Volatile private var poolDifficulty = 1.0
    @Volatile private var lastHashSample = 0L
    @Volatile private var lastSampleTime = 0L
    @Volatile private var hashRate = 0.0
    private val logs = ArrayDeque<String>()

    fun start() {
        if (!running.compareAndSet(false, true)) return
        startedAt.set(System.currentTimeMillis())
        totalHashes.set(0)
        accepted.set(0)
        rejected.set(0)
        bestShare.set(0)
        nonceCounter.set(0)
        extraNonce2Counter.set(1)
        logs.clear()
        log("Started — ${config.threads} CPU thread(s), target ${formatPool(config.poolUrl)}")
        connectionJob = scope.launch { connectionLoop() }
        statsJob = scope.launch {
            while (isActive && running.get()) {
                delay(1000L)
                val now = System.currentTimeMillis()
                val hashes = totalHashes.get()
                val elapsed = max(1L, now - lastSampleTime)
                hashRate = (hashes - lastHashSample) * 1000.0 / elapsed
                lastHashSample = hashes
                lastSampleTime = now
                emitStats()
            }
        }
    }

    fun stop() {
        running.set(false)
        closeSocket()
        connectionJob?.cancel()
        statsJob?.cancel()
        hashWorkers.forEach { it.cancel() }
        hashWorkers.clear()
        status = MinerStatus.STOPPED
        lastMessage = "Stopped"
        log("Miner stopped")
        emitStats()
        scope.cancel()
    }

    private suspend fun connectionLoop() {
        while (scope.isActive && running.get()) {
            try {
                status = MinerStatus.CONNECTING
                lastMessage = "Connecting to ${formatPool(config.poolUrl)}…"
                emitStats()
                connectAndMine()
            } catch (e: Exception) {
                if (!running.get()) break
                status = MinerStatus.ERROR
                lastMessage = e.localizedMessage ?: "Connection failed"
                log("Error: $lastMessage")
                emitStats()
            }
            if (!running.get()) break
            stopHashWorkers()
            status = MinerStatus.RECONNECTING
            lastMessage = "Reconnecting in 4s…"
            emitStats()
            delay(4000L)
        }
    }

    private suspend fun connectAndMine() {
        val (host, port) = parsePool(config.poolUrl)
        val sock = Socket()
        sock.tcpNoDelay = true
        sock.connect(InetSocketAddress(host, port), 12000)
        synchronized(socketLock) {
            socket = sock
            writer = OutputStreamWriter(sock.getOutputStream(), Charsets.UTF_8)
        }
        val reader = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.UTF_8))
        extranonce1 = ""
        extranonce2Size = 4
        currentJob = null
        nonceCounter.set(0)
        val subscribe = JSONObject().apply {
            put("id", 1)
            put("method", "mining.subscribe")
            put("params", JSONArray().put("FaizBitcoinMiner/1.0"))
        }
        sendLine(subscribe.toString())
        log("Connected to $host:$port")

        while (running.get() && !sock.isClosed) {
            val line = reader.readLine() ?: break
            if (line.isBlank()) continue
            val msg = runCatching { JSONObject(line) }.getOrNull() ?: continue
            handleMessage(msg)
        }
        closeSocket()
    }

    private fun handleMessage(msg: JSONObject) {
        val id = msg.optLong("id", -1)
        val method = msg.optString("method")
        val params = msg.optJSONArray("params") ?: JSONArray()
        val result = msg.opt("result")
        val error = msg.opt("error")

        when {
            method == "mining.ping" -> {
                sendLine(JSONObject().apply {
                    put("id", if (msg.has("id")) msg.get("id") else JSONObject.NULL)
                    put("result", true)
                    put("error", JSONObject.NULL)
                }.toString())
            }
            method == "mining.notify" -> {
                handleNotify(params)
            }
            method == "mining.set_difficulty" -> {
                poolDifficulty = params.optDouble(0, 1.0).coerceAtLeast(0.0001)
                log("Pool difficulty set to ${formatNumber(poolDifficulty)}")
                currentJob?.let { currentJob = it.copy(shareTarget = shareTargetFor(poolDifficulty)) }
                emitStats()
            }
            method == "mining.set_extranonce" -> {
                extranonce1 = params.optString(0, extranonce1)
                extranonce2Size = params.optInt(1, extranonce2Size)
                log("Pool updated extranonce")
            }
            id == 1L -> {
                if (error != JSONObject.NULL && error != null) {
                    status = MinerStatus.ERROR
                    lastMessage = "Subscribe failed: $error"
                    log(lastMessage)
                    emitStats()
                    return
                }
                val arr = result as? JSONArray
                extranonce1 = arr?.optString(1, "").orEmpty()
                extranonce2Size = arr?.optInt(2, 4) ?: 4
                status = MinerStatus.AUTHORIZING
                lastMessage = "Authorizing ${config.username}…"
                emitStats()
                sendLine(JSONObject().apply {
                    put("id", 2)
                    put("method", "mining.authorize")
                    put("params", JSONArray().put(config.username).put(config.password))
                }.toString())
            }
            id == 2L -> {
                val ok = result == true
                if (ok) {
                    status = MinerStatus.MINING
                    lastMessage = "Authorized — waiting for first job"
                    log("Pool authorized worker")
                    sendLine(JSONObject().apply {
                        put("id", 3)
                        put("method", "mining.suggest_difficulty")
                        put("params", JSONArray().put(0.01))
                    }.toString())
                    emitStats()
                } else {
                    status = MinerStatus.ERROR
                    lastMessage = "Pool rejected login: $result $error"
                    log(lastMessage)
                    emitStats()
                }
            }
            id >= 10L -> {
                if (error != JSONObject.NULL && error != null) {
                    rejected.incrementAndGet()
                    log("Share rejected: $error")
                } else if (result == true) {
                    accepted.incrementAndGet()
                    log("Share ACCEPTED (#${accepted.get()})")
                } else {
                    rejected.incrementAndGet()
                    log("Share rejected: $result")
                }
                emitStats()
            }
        }
    }

    private fun handleNotify(params: JSONArray) {
        val jobId = params.optString(0)
        val prevHashHex = params.optString(1)
        val coinbase1 = params.optString(2)
        val coinbase2 = params.optString(3)
        val merkleBranch = params.optJSONArray(4) ?: JSONArray()
        val versionHex = params.optString(5)
        val nbitsHex = params.optString(6)
        val ntimeHex = params.optString(7)
        val cleanJobs = params.optBoolean(8, true)

        // nbits arrives as big-endian hex of the compact difficulty integer.
        val nbits = nbitsHex.toInt(16)
        val networkTarget = targetFromCompact(nbits)
        val job = MiningJob(
            jobId = jobId,
            coinbaseBase = coinbase1 + extranonce1,
            coinbaseTail = coinbase2,
            merkleBranch = merkleBranch,
            versionHex = versionHex,
            prevHashHex = prevHashHex,
            nbitsHex = nbitsHex,
            ntimeHex = ntimeHex,
            networkTarget = networkTarget,
            shareTarget = shareTargetFor(poolDifficulty)
        )
        currentJob = job
        if (cleanJobs) {
            stopHashWorkers()
            nonceCounter.set(0)
        }
        if (status == MinerStatus.MINING || status == MinerStatus.AUTHORIZING) {
            startHashWorkers()
        }
        log("Job $jobId · diff ${formatNumber(poolDifficulty)}")
        emitStats()
    }

    private fun startHashWorkers() {
        if (hashWorkers.isNotEmpty()) return
        val count = config.threads.coerceIn(1, 8)
        repeat(count) { workerIndex ->
            hashWorkers.add(scope.launch(Dispatchers.Default) { hashLoop(workerIndex) })
        }
        lastHashSample = totalHashes.get()
        lastSampleTime = System.currentTimeMillis()
    }

    private fun stopHashWorkers() {
        hashWorkers.forEach { it.cancel() }
        hashWorkers.clear()
    }

    private fun hashLoop(workerIndex: Int) {
        val header = ByteArray(80)
        val digest = MessageDigest.getInstance("SHA-256")
        val oneTarget = BigInteger("00000000FFFF0000000000000000000000000000000000000000000000000000", 16)
        while (scope.isActive && running.get()) {
            val job = currentJob ?: run { Thread.sleep(50); continue }
            val extraNonce2 = extraNonce2Counter.get()
            val extraNonce2Hex = extraNonce2ToHex(extraNonce2, extranonce2Size)
            job.prefixFor(extraNonce2Hex).copyInto(header, 0, 0, 76)
            val shareTarget = job.shareTarget
            val networkTarget = job.networkTarget
            var localCount = 0L

            while (scope.isActive && running.get() && currentJob === job &&
                extraNonce2Counter.get() == extraNonce2
            ) {
                val nonce = nonceCounter.getAndIncrement() and 0xFFFFFFFFL
                header[76] = (nonce and 0xFF).toByte()
                header[77] = ((nonce shr 8) and 0xFF).toByte()
                header[78] = ((nonce shr 16) and 0xFF).toByte()
                header[79] = ((nonce shr 24) and 0xFF).toByte()

                digest.reset()
                val first = digest.digest(header)
                digest.reset()
                val hash = digest.digest(first)
                localCount++
                val value = BigInteger(1, hash.reversedArray())

                if (value <= shareTarget) {
                    bestShare.accumulateAndGet(oneTarget.divide(value.coerceAtLeast(BigInteger.ONE)).toLong()) { a, b -> max(a, b) }
                    val nonceHex = bytesToHex(byteArrayOf(
                        (nonce and 0xFF).toByte(),
                        ((nonce shr 8) and 0xFF).toByte(),
                        ((nonce shr 16) and 0xFF).toByte(),
                        ((nonce shr 24) and 0xFF).toByte()
                    ))
                    submitShare(job.jobId, extraNonce2Hex, job.ntimeHex, nonceHex)
                    extraNonce2Counter.incrementAndGet()
                    nonceCounter.set(0)
                    break
                }
                if (value <= networkTarget) {
                    log("BLOCK SOLVED! Submitting to network…")
                }
                if ((localCount and 4095L) == 0L) {
                    totalHashes.addAndGet(localCount)
                    localCount = 0L
                }
            }
            totalHashes.addAndGet(localCount)
            if (!running.get()) break
        }
    }

    private fun submitShare(jobId: String, extraNonce2Hex: String, ntimeHex: String, nonceHex: String) {
        val id = messageId.getAndIncrement()
        sendLine(JSONObject().apply {
            put("id", id)
            put("method", "mining.submit")
            put("params", JSONArray()
                .put(config.username)
                .put(jobId)
                .put(extraNonce2Hex)
                .put(ntimeHex)
                .put(nonceHex))
        }.toString())
    }

    private fun sendLine(line: String) {
        synchronized(writeLock) {
            try {
                val w = writer ?: return
                w.write(line)
                w.write("\n")
                w.flush()
            } catch (e: Exception) {
                log("Write failed: ${e.localizedMessage}")
            }
        }
    }

    private fun closeSocket() {
        synchronized(socketLock) {
            runCatching { socket?.close() }
            socket = null
            writer = null
        }
    }

    private fun log(text: String) {
        val time = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())
        synchronized(logs) {
            logs.addFirst("[$time] $text")
            while (logs.size > 8) logs.removeLast()
        }
        lastMessage = text
    }

    private fun emitStats() {
        val list = synchronized(logs) { logs.toList() }
        onStats(
            MinerStats(
                status = status,
                hashRate = hashRate,
                totalHashes = totalHashes.get(),
                accepted = accepted.get().toInt(),
                rejected = rejected.get().toInt(),
                bestShareDifficulty = bestShare.get().toDouble(),
                poolDifficulty = poolDifficulty,
                secondsPerShare = if (hashRate > 0.0 && poolDifficulty > 0.0) {
                    poolDifficulty * 4294967296.0 / hashRate
                } else 0.0,
                jobId = currentJob?.jobId ?: "—",
                uptimeSeconds = if (running.get()) (System.currentTimeMillis() - startedAt.get()) / 1000 else 0L,
                lastMessage = lastMessage,
                logs = list
            )
        )
    }

    companion object {
        const val MAX_TARGET_HEX = "00000000FFFF0000000000000000000000000000000000000000000000000000"
        val ONE_TARGET = BigInteger(MAX_TARGET_HEX, 16)

        fun parsePool(url: String): Pair<String, Int> {
            val clean = url.trim()
                .removePrefix("stratum+tcp://")
                .removePrefix("stratum://")
                .removePrefix("tcp://")
                .removeSuffix("/")
            val host = clean.substringBeforeLast(':')
            val port = clean.substringAfterLast(':').toIntOrNull() ?: 3333
            require(host.isNotBlank()) { "Enter a pool like stratum+tcp://btc.f2pool.com:1314" }
            return host to port
        }

        fun formatPool(url: String): String = runCatching {
            val (h, p) = parsePool(url)
            "$h:$p"
        }.getOrDefault(url)

        fun zeroHex(bytes: Int): String = "00".repeat(bytes.coerceIn(1, 32))

        fun extraNonce2ToHex(value: Long, size: Int): String {
            val bytes = ByteArray(size.coerceIn(1, 8))
            var v = value
            for (i in bytes.indices.reversed()) {
                bytes[i] = (v and 0xFF).toByte()
                v = v shr 8
            }
            return bytesToHex(bytes)
        }

        fun targetFromCompact(nbits: Int): BigInteger {
            val exponent = (nbits ushr 24) and 0xFF
            val mantissa = nbits and 0xFFFFFF
            if (mantissa == 0) return BigInteger.ZERO
            return if (exponent >= 3) {
                BigInteger.valueOf(mantissa.toLong()).shiftLeft(8 * (exponent - 3))
            } else {
                BigInteger.valueOf(mantissa.toLong()).shiftRight(8 * (3 - exponent))
            }
        }

        fun shareTargetFor(difficulty: Double): BigInteger {
            val d = difficulty.coerceAtLeast(0.0001)
            return ONE_TARGET.toBigDecimal().divide(BigDecimal.valueOf(d), 0, RoundingMode.FLOOR).toBigInteger()
                .coerceAtLeast(BigInteger.ONE)
        }

        fun doubleSha256(data: ByteArray): ByteArray {
            val d = MessageDigest.getInstance("SHA-256")
            return d.digest(d.digest(data))
        }

        /** Stratum prevhash: swap bytes inside each 32-bit word, keeping word order. */
        fun wordSwap32(bytes: ByteArray): ByteArray {
            val out = ByteArray(bytes.size)
            for (i in bytes.indices step 4) {
                val end = minOf(i + 4, bytes.size)
                for (j in 0 until end - i) out[i + j] = bytes[end - 1 - j]
            }
            return out
        }

        fun hexToBytes(hex: String): ByteArray {
            val clean = if (hex.length % 2 == 0) hex else "0$hex"
            val out = ByteArray(clean.length / 2)
            for (i in out.indices) {
                out[i] = ((hexChar(clean[i * 2]) shl 4) or hexChar(clean[i * 2 + 1])).toByte()
            }
            return out
        }

        private fun hexChar(c: Char): Int = when (c) {
            in '0'..'9' -> c - '0'
            in 'a'..'f' -> c - 'a' + 10
            in 'A'..'F' -> c - 'A' + 10
            else -> 0
        }

        fun bytesToHex(bytes: ByteArray): String {
            val chars = "0123456789abcdef".toCharArray()
            val sb = StringBuilder(bytes.size * 2)
            for (b in bytes) {
                sb.append(chars[(b.toInt() ushr 4) and 0xF])
                sb.append(chars[b.toInt() and 0xF])
            }
            return sb.toString()
        }

        fun formatRate(hps: Double): String = when {
            hps >= 1_000_000 -> "%.2f MH/s".format(hps / 1_000_000)
            hps >= 1_000 -> "%.1f kH/s".format(hps / 1_000)
            else -> "%.0f H/s".format(hps)
        }

        fun formatHashes(hashes: Long): String = when {
            hashes >= 1_000_000_000 -> "%.2f GH".format(hashes / 1_000_000_000.0)
            hashes >= 1_000_000 -> "%.2f MH".format(hashes / 1_000_000.0)
            hashes >= 1_000 -> "%.1f kH".format(hashes / 1_000.0)
            else -> "$hashes H"
        }

        fun formatNumber(value: Double): String = when {
            value >= 1_000_000_000 -> "%.2f G".format(value / 1_000_000_000)
            value >= 1_000_000 -> "%.2f M".format(value / 1_000_000)
            value >= 1_000 -> "%.2f k".format(value / 1_000)
            else -> "%.4f".format(value)
        }

        fun formatUptime(seconds: Long): String = "%02d:%02d:%02d".format(
            seconds / 3600, (seconds % 3600) / 60, seconds % 60
        )

        fun formatDuration(seconds: Double): String = when {
            seconds <= 0.0 -> "—"
            seconds < 60 -> "%.0f s".format(seconds)
            seconds < 3600 -> "%.1f min".format(seconds / 60)
            seconds < 86400 -> "%.1f hrs".format(seconds / 3600)
            seconds < 86400 * 365 -> "%.1f days".format(seconds / 86400)
            else -> "%.1f years".format(seconds / (86400 * 365))
        }
    }
}
