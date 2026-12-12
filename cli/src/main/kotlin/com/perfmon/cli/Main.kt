package com.perfmon.cli

import com.perfmon.core.DeviceSnapshot
import com.perfmon.core.HelloFrame
import com.perfmon.core.Wire
import com.perfmon.core.net.DashboardServer
import java.io.File
import java.net.Socket
import kotlin.math.sin
import kotlin.random.Random
import kotlin.system.exitProcess
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Two jobs:
 * - `serve [port]`  starts the real dashboard server with synthetic data, so the page can be
 *                   developed and screenshotted without a phone on the network.
 * - anything else   connects to a real probe and prints the stream as a table.
 */
fun main(args: Array<String>) {
    if (args.firstOrNull() == "serve") {
        serve(args.getOrNull(1)?.toIntOrNull() ?: DEFAULT_PORT)
        return
    }
    connect(
        host = args.getOrNull(0)?.takeIf { it.isNotBlank() } ?: "127.0.0.1",
        port = args.getOrNull(1)?.toIntOrNull() ?: DEFAULT_PORT,
    )
}

private fun connect(host: String, port: Int) {
    val socket = runCatching { Socket(host, port) }.getOrElse {
        System.err.println("cannot reach $host:$port - ${it.message}")
        exitProcess(1)
    }
    var headerPrinted = false
    socket.use {
        it.getOutputStream().write(
            "GET /stream HTTP/1.1\r\nHost: $host:$port\r\nAccept: application/x-ndjson\r\n\r\n"
                .toByteArray()
        )
        it.getOutputStream().flush()
        var inBody = false
        it.getInputStream().bufferedReader().forEachLine { line ->
            if (!inBody) {
                if (line.isEmpty()) inBody = true
                return@forEachLine
            }
            if (line.isBlank()) return@forEachLine
            val type = runCatching {
                Wire.json.parseToJsonElement(line).jsonObject["type"]?.jsonPrimitive?.contentOrNull
            }.getOrNull()
            when (type) {
                "hello" -> println("connected: $line")
                "sample" -> {
                    if (!headerPrinted) {
                        println(
                            pad("CPU", 7) + pad("RAM", 12) + pad("GPU", 7) + pad("NET", 14) +
                                pad("ROM-IO", 18) + pad("ROM", 12) + "MODE"
                        )
                        headerPrinted = true
                    }
                    Wire.decodeSnapshot(line)?.let(::printRow)
                }
            }
        }
    }
}

private fun printRow(snapshot: DeviceSnapshot) {
    val net = "${snapshot.netRxKbS?.toLong() ?: "-"}/${snapshot.netTxKbS?.toLong() ?: "-"} KiB/s"
    val io = "${snapshot.romReadKbS?.toLong() ?: "-"}/${snapshot.romWriteKbS?.toLong() ?: "-"} KiB/s"
    println(
        pad(snapshot.cpuPercent?.let { "%.1f%%".format(it) } ?: "--", 7) +
            pad(mb(snapshot.ramUsedMb), 12) +
            pad(snapshot.gpuPercent?.let { "%.1f%%".format(it) } ?: "--", 7) +
            pad(net, 14) +
            pad(io, 18) +
            pad(mb(snapshot.storageUsedMb), 12) +
            snapshot.samplingMode
    )
}

private fun serve(port: Int) {
    val page = listOf(
        "app/src/main/assets/dashboard.html",
        "../app/src/main/assets/dashboard.html",
    ).map(::File).firstOrNull { it.isFile }
        ?: run {
            System.err.println("dashboard.html not found; run from the repo root")
            exitProcess(1)
        }

    val started = System.currentTimeMillis()
    var i = 0

    val server = DashboardServer(
        port = port,
        page = { page.readText() },
        greeting = {
            Wire.encode(
                HelloFrame(
                    device = "realme RMX3370 (mock)",
                    model = "RMX3370",
                    sdk = 31,
                    cores = 8,
                    intervalMs = 200,
                    gpuPath = "Adreno620v2",
                )
            )
        },
        onClientCountChanged = { println("clients: $it") },
    )

    if (!server.start()) {
        System.err.println("cannot bind $port")
        exitProcess(1)
    }
    println("dashboard: http://127.0.0.1:$port/")

    while (true) {
        val t = (System.currentTimeMillis() - started) / 1000.0
        i++
        val spike = if (i % 40 < 8) Random.nextDouble(35.0, 55.0) else 0.0
        server.broadcast(
            Wire.encode(
                DeviceSnapshot(
                    ts = (t * 1000).toLong(),
                    wallTs = System.currentTimeMillis(),
                    cpuPercent = (28 + 14 * sin(t / 3) + spike + Random.nextDouble(-3.0, 3.0)).coerceIn(2.0, 100.0),
                    cpuCount = 8,
                    cpuFreqKhz = listOf(1363, 1363, 1363, 1363, 1804, 1804, 652, 806),
                    ramTotalMb = 7396,
                    ramUsedMb = (4700 + 220 * sin(t / 7)).toLong(),
                    netRxKbS = (60 + 40 * sin(t / 2.2)).coerceAtLeast(0.0),
                    netTxKbS = (18 + 12 * sin(t / 1.7)).coerceAtLeast(0.0),
                    netRxTotal = 0,
                    netTxTotal = 0,
                    gpuPercent = (22 + 16 * sin(t / 2.6) + spike).coerceIn(0.0, 100.0),
                    gpuFreqKhz = 0,
                    gpuModel = "Adreno620v2",
                    storageTotalMb = 110335,
                    storageUsedMb = 27993,
                    romReadKbS = (240 + 900 * (sin(t / 1.4).coerceAtLeast(0.0))).coerceAtLeast(0.0),
                    romWriteKbS = (120 + 640 * (sin(t / 1.9 + 1).coerceAtLeast(0.0))).coerceAtLeast(0.0),
                    samplingMode = "full",
                )
            )
        )
        Thread.sleep(200)
    }
}

private fun mb(value: Long?): String = value?.let { "${it}MB" } ?: "--"

private fun pad(text: String, width: Int): String = text.padEnd(width)

const val DEFAULT_PORT = 8787
