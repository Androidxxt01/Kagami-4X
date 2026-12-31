// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.common

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.math.abs

data class ConnectionTestResult(
	val host: String,
	val reachable: Boolean,
	val samples: Int,
	val received: Int,
	val minMs: Double,
	val avgMs: Double,
	val maxMs: Double,
	val jitterMs: Double,
	val remotePlayPortOpen: Boolean
)
{
	val lossPercent: Int
		get() = if(samples <= 0) 100 else (((samples - received) * 100) / samples).coerceIn(0, 100)
}

object ConnectionTester
{
	suspend fun runTest(host: String, sampleCount: Int = 8): ConnectionTestResult = withContext(Dispatchers.IO) {
		val cleanHost = host.trim()
		val rtts = mutableListOf<Double>()
		var port9295Open = false

		// Check Remote Play TCP port 9295 (PS4/PS5 session handshake port)
		runCatching {
			Socket().use { sock ->
				val t0 = System.nanoTime()
				sock.connect(InetSocketAddress(cleanHost, 9295), 1500)
				val dt = (System.nanoTime() - t0) / 1_000_000.0
				port9295Open = true
				rtts.add(dt)
			}
		}

		// Measure RTT via ICMP isReachable or TCP connect fallback
		val addr = runCatching { InetAddress.getByName(cleanHost) }.getOrNull()
		val remaining = if(port9295Open) sampleCount - 1 else sampleCount
		repeat(remaining.coerceAtLeast(1)) {
			val t0 = System.nanoTime()
			var ok = false
			if(port9295Open)
			{
				ok = runCatching {
					Socket().use { s ->
						s.connect(InetSocketAddress(cleanHost, 9295), 1200)
						true
					}
				}.getOrDefault(false)
			}
			else if(addr != null)
			{
				ok = runCatching { addr.isReachable(1200) }.getOrDefault(false)
			}
			if(ok)
			{
				rtts.add((System.nanoTime() - t0) / 1_000_000.0)
			}
		}

		if(rtts.isEmpty())
		{
			return@withContext ConnectionTestResult(
				host = cleanHost,
				reachable = false,
				samples = sampleCount,
				received = 0,
				minMs = 0.0,
				avgMs = 0.0,
				maxMs = 0.0,
				jitterMs = 0.0,
				remotePlayPortOpen = port9295Open
			)
		}

		var jitterSum = 0.0
		for(i in 1 until rtts.size)
			jitterSum += abs(rtts[i] - rtts[i - 1])
		val jitter = if(rtts.size > 1) jitterSum / (rtts.size - 1) else 0.0

		ConnectionTestResult(
			host = cleanHost,
			reachable = true,
			samples = sampleCount,
			received = rtts.size,
			minMs = rtts.min(),
			avgMs = rtts.average(),
			maxMs = rtts.max(),
			jitterMs = jitter,
			remotePlayPortOpen = port9295Open
		)
	}
}
