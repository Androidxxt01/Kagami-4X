// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.settings

import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import com.metallic.chiaki.R
import com.metallic.chiaki.databinding.ActivitySettingsBinding
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

interface TitleFragment
{
	fun getTitle(resources: Resources): String
}

class SettingsActivity : AppCompatActivity(),
	PreferenceFragmentCompat.OnPreferenceStartFragmentCallback,
	PreferenceFragmentCompat.OnPreferenceStartScreenCallback
{
	companion object
	{
		const val EXTRA_INITIAL_SCREEN_KEY = "initial_screen_key"
	}

	private data class SettingsTab(
		val key: String,
		val titleRes: Int,
		val iconRes: Int
	)

	private val tabs = listOf(
		SettingsTab("screen_consoles", R.string.preferences_category_title_consoles, R.drawable.ic_console_simple),
		SettingsTab("screen_stream", R.string.preferences_screen_stream_title, R.drawable.ic_low_latency),
		SettingsTab("screen_video", R.string.preferences_category_title_video, R.drawable.ic_resolution),
		SettingsTab("screen_controls", R.string.preferences_category_title_controls, R.drawable.ic_gamepad),
		SettingsTab("screen_audio", R.string.preferences_category_title_audio, R.drawable.ic_volume),
		SettingsTab("screen_system", R.string.preferences_category_title_system, R.drawable.ic_settings)
	)

	private lateinit var binding: ActivitySettingsBinding
	private var activeTabKey: String = "screen_consoles"
	private val tabViews = mutableMapOf<String, View>()

	private val uiHandler = Handler(Looper.getMainLooper())
	private val clockFormat = SimpleDateFormat("HH:mm", Locale.getDefault())
	private val clockTicker = object : Runnable {
		override fun run()
		{
			binding.settingsClockText.text = clockFormat.format(Date())
			uiHandler.postDelayed(this, 15_000L)
		}
	}

	override fun onCreate(savedInstanceState: Bundle?)
	{
		super.onCreate(savedInstanceState)
		binding = ActivitySettingsBinding.inflate(layoutInflater)
		setContentView(binding.root)

		binding.backButton.setOnClickListener {
			onBackPressedDispatcher.onBackPressed()
		}

		val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
		if(isLandscape)
		{
			binding.portraitTabsScroll.visibility = View.GONE
			binding.landscapeRailScroll.visibility = View.VISIBLE
			binding.landscapeRailDivider.visibility = View.VISIBLE
			buildLandscapeRail()
		}
		else
		{
			binding.portraitTabsScroll.visibility = View.VISIBLE
			binding.landscapeRailScroll.visibility = View.GONE
			binding.landscapeRailDivider.visibility = View.GONE
			buildPortraitPills()
		}

		supportFragmentManager.addOnBackStackChangedListener {
			val current = supportFragmentManager.findFragmentById(R.id.settingsFragment) as? TitleFragment
			if(current != null)
				binding.titleTextView.text = current.getTitle(resources)
		}

		val requestedKey = intent?.getStringExtra(EXTRA_INITIAL_SCREEN_KEY)
		val initialTab = tabs.firstOrNull { it.key == requestedKey } ?: tabs.first()
		selectTab(initialTab.key)
	}

	override fun onResume()
	{
		super.onResume()
		binding.settingsClockText.text = clockFormat.format(Date())
		uiHandler.removeCallbacks(clockTicker)
		uiHandler.postDelayed(clockTicker, 15_000L)
	}

	override fun onPause()
	{
		super.onPause()
		uiHandler.removeCallbacks(clockTicker)
	}

	private fun buildPortraitPills()
	{
		val density = resources.displayMetrics.density
		binding.portraitTabsContainer.removeAllViews()
		tabViews.clear()

		tabs.forEach { tab ->
			val pill = LinearLayout(this).apply {
				orientation = LinearLayout.HORIZONTAL
				gravity = Gravity.CENTER_VERTICAL
				isClickable = true
				isFocusable = true
				setPadding((14 * density).toInt(), (8 * density).toInt(), (14 * density).toInt(), (8 * density).toInt())
				layoutParams = LinearLayout.LayoutParams(
					LinearLayout.LayoutParams.WRAP_CONTENT,
					LinearLayout.LayoutParams.WRAP_CONTENT
				).apply {
					marginEnd = (8 * density).toInt()
				}
			}
			val icon = ImageView(this).apply {
				setImageResource(tab.iconRes)
				layoutParams = LinearLayout.LayoutParams((16 * density).toInt(), (16 * density).toInt()).apply {
					marginEnd = (6 * density).toInt()
				}
			}
			val label = TextView(this).apply {
				text = getString(tab.titleRes)
				textSize = 13f
				setTypeface(null, Typeface.BOLD)
			}
			pill.addView(icon)
			pill.addView(label)
			pill.setOnClickListener { selectTab(tab.key) }
			binding.portraitTabsContainer.addView(pill)
			tabViews[tab.key] = pill
		}
	}

	private fun buildLandscapeRail()
	{
		val density = resources.displayMetrics.density
		binding.landscapeRailContainer.removeAllViews()
		tabViews.clear()

		tabs.forEach { tab ->
			val row = LinearLayout(this).apply {
				orientation = LinearLayout.HORIZONTAL
				gravity = Gravity.CENTER_VERTICAL
				isClickable = true
				isFocusable = true
				setPadding((14 * density).toInt(), (12 * density).toInt(), (14 * density).toInt(), (12 * density).toInt())
				layoutParams = LinearLayout.LayoutParams(
					LinearLayout.LayoutParams.MATCH_PARENT,
					LinearLayout.LayoutParams.WRAP_CONTENT
				).apply {
					bottomMargin = (6 * density).toInt()
				}
			}
			val icon = ImageView(this).apply {
				setImageResource(tab.iconRes)
				layoutParams = LinearLayout.LayoutParams((18 * density).toInt(), (18 * density).toInt()).apply {
					marginEnd = (10 * density).toInt()
				}
			}
			val label = TextView(this).apply {
				text = getString(tab.titleRes)
				textSize = 13.5f
				setTypeface(null, Typeface.BOLD)
				maxLines = 1
			}
			row.addView(icon)
			row.addView(label)
			row.setOnClickListener { selectTab(tab.key) }
			binding.landscapeRailContainer.addView(row)
			tabViews[tab.key] = row
		}
	}

	private fun selectTab(tabKey: String)
	{
		activeTabKey = tabKey
		val tab = tabs.firstOrNull { it.key == tabKey } ?: tabs.first()
		val tabTitle = getString(tab.titleRes)
		updateTabHighlights()

		// Clear any nested sub-fragment backstack when switching top-level category
		while(supportFragmentManager.backStackEntryCount > 0)
			supportFragmentManager.popBackStackImmediate()

		val fragment = SettingsFragment().apply {
			arguments = Bundle().apply {
				putString(PreferenceFragmentCompat.ARG_PREFERENCE_ROOT, tab.key)
				putString(SettingsFragment.ARG_SCREEN_TITLE, tabTitle)
			}
		}
		replaceFragment(fragment, false)
		binding.titleTextView.text = tabTitle
		binding.subtitleTextView.text = getString(R.string.title_settings)
	}

	private fun updateTabHighlights()
	{
		val darkText = 0xFF070B14.toInt()
		val primaryText = ContextCompat.getColor(this, R.color.text_primary)
		val secondaryText = ContextCompat.getColor(this, R.color.text_secondary)
		val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

		tabViews.forEach { (key, view) ->
			val active = key == activeTabKey
			val container = view as LinearLayout
			val icon = container.getChildAt(0) as ImageView
			val label = container.getChildAt(1) as TextView

			if(active)
			{
				container.setBackgroundResource(R.drawable.bg_ps5_pill_active)
				icon.setColorFilter(darkText)
				label.setTextColor(darkText)
			}
			else
			{
				container.setBackgroundResource(if(isLandscape) R.drawable.bg_ps5_drawer_item else R.drawable.bg_ps5_pill_inactive)
				icon.setColorFilter(if(isLandscape) primaryText else secondaryText)
				label.setTextColor(if(isLandscape) primaryText else secondaryText)
			}
		}
	}

	override fun onPreferenceStartScreen(caller: PreferenceFragmentCompat, pref: androidx.preference.PreferenceScreen): Boolean
	{
		val fragment = SettingsFragment().apply {
			arguments = Bundle().apply {
				putString(PreferenceFragmentCompat.ARG_PREFERENCE_ROOT, pref.key)
				putString(SettingsFragment.ARG_SCREEN_TITLE, pref.title?.toString())
			}
		}
		replaceFragment(fragment, true)
		return true
	}

	override fun onPreferenceStartFragment(caller: PreferenceFragmentCompat, pref: Preference) = when(pref.fragment)
	{
		SettingsRegisteredHostsFragment::class.java.canonicalName -> {
			replaceFragment(SettingsRegisteredHostsFragment(), true)
			true
		}
		SettingsTouchControlsFragment::class.java.canonicalName -> {
			replaceFragment(SettingsTouchControlsFragment(), true)
			true
		}
		SettingsLogsFragment::class.java.canonicalName -> {
			replaceFragment(SettingsLogsFragment(), true)
			true
		}
		SettingsAboutFragment::class.java.canonicalName -> {
			replaceFragment(SettingsAboutFragment(), true)
			true
		}
		else -> false
	}

	private fun replaceFragment(fragment: Fragment, addToBackStack: Boolean)
	{
		supportFragmentManager.beginTransaction()
			.setCustomAnimations(android.R.anim.fade_in, android.R.anim.fade_out)
			.replace(R.id.settingsFragment, fragment)
			.also {
				if(addToBackStack)
					it.addToBackStack(null)
			}
			.commit()
		(fragment as? TitleFragment)?.let {
			binding.titleTextView.text = it.getTitle(resources)
		}
	}
}
