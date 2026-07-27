package ua.com.programmer.agentventa.presentation.features.settings

import android.content.SharedPreferences
import android.os.Bundle
import androidx.fragment.app.activityViewModels
import androidx.preference.PreferenceFragmentCompat
import androidx.work.ExistingPeriodicWorkPolicy
import dagger.hilt.android.AndroidEntryPoint
import ua.com.programmer.agentventa.R
import ua.com.programmer.agentventa.infrastructure.relay.RelayRestSyncWorker
import ua.com.programmer.agentventa.presentation.common.viewmodel.SharedViewModel

@AndroidEntryPoint
class ApplicationSettingsFragment: PreferenceFragmentCompat(), SharedPreferences.OnSharedPreferenceChangeListener {

    private val sharedModel: SharedViewModel by activityViewModels()

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.pref_general, rootKey)
    }

    override fun onResume() {
        super.onResume()
        preferenceManager.sharedPreferences?.registerOnSharedPreferenceChangeListener(this)
    }

    override fun onPause() {
        super.onPause()
        preferenceManager.sharedPreferences?.unregisterOnSharedPreferenceChangeListener(this)
    }

    override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences?, key: String?) {
        val pref = key ?: return
        when (pref) {
            "show_rests_only" -> {
                sharedModel.setRestsOnly(sharedPreferences?.getBoolean(pref, false) ?: false)
            }
            "sort_by_name" -> {
                sharedModel.setSortByName(sharedPreferences?.getBoolean(pref, false) ?: false)
            }
            "highlight_goods_in_order" -> {
                sharedModel.setHighlightOrderedItems(sharedPreferences?.getBoolean(pref, false) ?: false)
            }
            "item_editor_short_screen" -> {
                sharedModel.setBriefItemEditor(sharedPreferences?.getBoolean(pref, false) ?: false)
            }
            "default_item_quantity" -> {
                val value = sharedPreferences?.getString(pref, "")
                    ?.replace(",", ".")
                    ?.toDoubleOrNull() ?: 0.0
                sharedModel.setDefaultQuantity(value)
            }
            "websocket_idle_interval_minutes" -> {
                val intervalMinutes = sharedPreferences?.getString(pref, "15")?.toIntOrNull() ?: 15
                // Reschedule the periodic REST relay background sync.
                RelayRestSyncWorker.schedule(
                    requireContext(),
                    intervalMinutes.toLong(),
                    ExistingPeriodicWorkPolicy.UPDATE
                )
            }
        }
    }
}
