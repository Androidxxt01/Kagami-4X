// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.main

import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.PopupMenu
import androidx.core.content.ContextCompat
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import com.metallic.chiaki.R
import com.metallic.chiaki.common.DiscoveredDisplayHost
import com.metallic.chiaki.common.DisplayHost
import com.metallic.chiaki.common.ManualDisplayHost
import com.metallic.chiaki.databinding.ItemAddConsoleBinding
import com.metallic.chiaki.databinding.ItemDisplayHostBinding
import com.metallic.chiaki.lib.DiscoveryHost

class DisplayHostRecyclerViewAdapter(
	val clickCallback: (DisplayHost) -> Unit,
	val wakeupCallback: (DisplayHost) -> Unit,
	val editCallback: (DisplayHost) -> Unit,
	val deleteCallback: (DisplayHost) -> Unit,
	val addConsoleCallback: () -> Unit,
	private val isHorizontalCarousel: Boolean = false
): RecyclerView.Adapter<RecyclerView.ViewHolder>()
{
	companion object
	{
		private const val VIEW_TYPE_HOST = 0
		private const val VIEW_TYPE_ADD = 1
	}

	var hosts: List<DisplayHost> = listOf()
		set(value)
		{
			field = value
			notifyDataSetChanged()
		}

	class HostViewHolder(val binding: ItemDisplayHostBinding): RecyclerView.ViewHolder(binding.root)
	class AddViewHolder(val binding: ItemAddConsoleBinding): RecyclerView.ViewHolder(binding.root)

	override fun getItemViewType(position: Int): Int =
		if(position < hosts.size) VIEW_TYPE_HOST else VIEW_TYPE_ADD

	override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder
	{
		val inflater = LayoutInflater.from(parent.context)
		val density = parent.resources.displayMetrics.density
		return if(viewType == VIEW_TYPE_HOST)
		{
			val binding = ItemDisplayHostBinding.inflate(inflater, parent, false)
			if(isHorizontalCarousel)
			{
				val lp = binding.root.layoutParams ?: ViewGroup.MarginLayoutParams(
					(256 * density).toInt(),
					ViewGroup.LayoutParams.WRAP_CONTENT
				)
				lp.width = (256 * density).toInt()
				binding.root.layoutParams = lp
			}
			HostViewHolder(binding)
		}
		else
		{
			val binding = ItemAddConsoleBinding.inflate(inflater, parent, false)
			if(isHorizontalCarousel)
			{
				val lp = binding.root.layoutParams ?: ViewGroup.MarginLayoutParams(
					(210 * density).toInt(),
					ViewGroup.LayoutParams.WRAP_CONTENT
				)
				lp.width = (210 * density).toInt()
				binding.root.layoutParams = lp
			}
			else
			{
				binding.addConsoleCardRoot.minimumHeight = (68 * density).toInt()
			}
			AddViewHolder(binding)
		}
	}

	override fun getItemCount() = hosts.size + 1

	override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int)
	{
		if(holder is AddViewHolder)
		{
			holder.binding.root.setOnClickListener { addConsoleCallback() }
			return
		}

		val hostHolder = holder as HostViewHolder
		val context = hostHolder.itemView.context
		val host = hosts[position]
		hostHolder.binding.also {
			it.platformLabelTextView.text = if(host.isPS5) "PS5" else "PS4"
			it.nameTextView.text = host.name
			it.hostTextView.text = context.getString(R.string.display_host_host, host.host)

			val id = host.id
			if(id != null)
			{
				it.idTextView.isVisible = true
				it.idTextView.text = context.getString(
					if(host.isRegistered)
						R.string.display_host_id_registered
					else
						R.string.display_host_id_unregistered,
					id
				)
			}
			else
			{
				it.idTextView.isGone = true
				it.idTextView.text = ""
			}

			val appInfo = (host as? DiscoveredDisplayHost)?.discoveredHost?.let { discoveredHost ->
				if(discoveredHost.runningAppName != null || discoveredHost.runningAppTitleid != null)
					context.getString(R.string.display_host_app_title_id, discoveredHost.runningAppName ?: "", discoveredHost.runningAppTitleid ?: "")
				else
					""
			} ?: ""
			it.bottomInfoTextView.text = appInfo
			it.bottomInfoTextView.isVisible = appInfo.isNotEmpty()

			val (badgeText, badgeColorRes) = if(host is DiscoveredDisplayHost)
			{
				when(host.discoveredHost.state)
				{
					DiscoveryHost.State.READY -> context.getString(R.string.home_status_ready) to R.color.status_ready
					DiscoveryHost.State.STANDBY -> context.getString(R.string.home_status_standby) to R.color.status_standby
					else -> "LAN" to R.color.primary
				}
			}
			else
			{
				context.getString(R.string.home_status_manual) to R.color.status_offline
			}
			val resolvedColor = ContextCompat.getColor(context, badgeColorRes)
			it.discoveredIndicatorLayout.isVisible = true
			it.statusBadgeTextView.text = badgeText
			it.statusBadgeTextView.setTextColor(resolvedColor)
			it.statusDotView.backgroundTintList = ColorStateList.valueOf(resolvedColor)

			it.stateIndicatorImageView.setImageResource(
				when
				{
					host is DiscoveredDisplayHost -> when(host.discoveredHost.state)
					{
						DiscoveryHost.State.STANDBY -> if(host.isPS5) R.drawable.ic_console_ps5_standby else R.drawable.ic_console_standby
						DiscoveryHost.State.READY -> if(host.isPS5) R.drawable.ic_console_ps5_ready else R.drawable.ic_console_ready
						else -> if(host.isPS5) R.drawable.ic_console_ps5 else R.drawable.ic_console
					}
					host.isPS5 -> R.drawable.ic_console_ps5
					else -> R.drawable.ic_console
				}
			)

			it.root.setOnClickListener { clickCallback(host) }

			val canWakeup = host.registeredHost != null
			val canEditDelete = host is ManualDisplayHost
			if(canWakeup || canEditDelete)
			{
				it.menuButton.isVisible = true
				it.menuButton.setOnClickListener { _ ->
					val menu = PopupMenu(context, it.menuButton)
					menu.menuInflater.inflate(R.menu.display_host, menu.menu)
					menu.menu.findItem(R.id.action_wakeup).isVisible = canWakeup
					menu.menu.findItem(R.id.action_edit).isVisible = canEditDelete
					menu.menu.findItem(R.id.action_delete).isVisible = canEditDelete
					menu.setOnMenuItemClickListener { menuItem ->
						when(menuItem.itemId)
						{
							R.id.action_wakeup -> wakeupCallback(host)
							R.id.action_edit -> editCallback(host)
							R.id.action_delete -> deleteCallback(host)
							else -> return@setOnMenuItemClickListener false
						}
						true
					}
					menu.show()
				}
			}
			else
			{
				it.menuButton.isGone = true
				it.menuButton.setOnClickListener(null)
			}
		}
	}
}