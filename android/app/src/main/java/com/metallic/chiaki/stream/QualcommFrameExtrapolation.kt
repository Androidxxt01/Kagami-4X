// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.stream

object QualcommFrameExtrapolation
{
	init
	{
		runCatching { System.loadLibrary("chiaki-jni") }
	}

	@JvmStatic
	external fun load(): Boolean

	@JvmStatic
	external fun extrapolate(olderTex: Int, newerTex: Int, outputTex: Int, scaleFactor: Float): Int

	@JvmStatic
	external fun getGpuRenderer(): String
}
