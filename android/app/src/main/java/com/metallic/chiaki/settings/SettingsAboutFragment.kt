// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.settings

import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Resources
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.pm.PackageInfoCompat
import androidx.fragment.app.Fragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.metallic.chiaki.R
import com.metallic.chiaki.databinding.FragmentSettingsAboutBinding

class SettingsAboutFragment: Fragment(), TitleFragment
{
	companion object
	{
		private const val REPOSITORY_URL = "https://github.com/Androidxxt01/Chiaki-android-new"
		private const val LICENSE_URL = "https://www.gnu.org/licenses/agpl-3.0.html"
	}

	private var _binding: FragmentSettingsAboutBinding? = null
	private val binding get() = _binding!!

	override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
		FragmentSettingsAboutBinding.inflate(inflater, container, false).let {
			_binding = it
			it.root
		}

	override fun onViewCreated(view: View, savedInstanceState: Bundle?)
	{
		super.onViewCreated(view, savedInstanceState)

		val context = requireContext()
		val packageInfo = runCatching {
			if(Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
				context.packageManager.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0))
			else
				@Suppress("DEPRECATION")
				context.packageManager.getPackageInfo(context.packageName, 0)
		}.getOrNull()

		val versionName = packageInfo?.versionName ?: "1.0.0"
		val versionCode = packageInfo?.let { PackageInfoCompat.getLongVersionCode(it) } ?: 1L
		binding.versionTextView.text = getString(R.string.about_version_format, versionName, versionCode)

		binding.githubButton.setOnClickListener {
			openUrl(REPOSITORY_URL)
		}

		binding.licenseButton.setOnClickListener {
			MaterialAlertDialogBuilder(context)
				.setTitle(R.string.about_license_title)
				.setMessage(R.string.about_license_dialog_body)
				.setPositiveButton(android.R.string.ok, null)
				.setNeutralButton(R.string.about_license_open_web) { _, _ ->
					openUrl(LICENSE_URL)
				}
				.show()
		}
	}

	private fun openUrl(url: String)
	{
		runCatching {
			startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
		}
	}

	override fun onDestroyView()
	{
		super.onDestroyView()
		_binding = null
	}

	override fun getTitle(resources: Resources): String = resources.getString(R.string.preferences_about_title)
}
