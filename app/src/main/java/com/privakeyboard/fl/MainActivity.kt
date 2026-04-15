package com.privakeyboard.fl

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.ArrayAdapter
import android.widget.ImageView
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.GravityCompat
import androidx.lifecycle.lifecycleScope
import com.privakeyboard.fl.core.AppContainer
import com.privakeyboard.fl.data.AppSettings
import com.privakeyboard.fl.databinding.ActivityMainBinding
import com.privakeyboard.fl.fl.FederatedSyncScheduler
import com.privakeyboard.fl.fl.TypingSyncCoordinator
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {
    private lateinit var binding: ActivityMainBinding

    private val themeKeys = listOf("ocean", "sunset", "mint")
    private val protocolKeys = listOf("stream_fedavg_v1", "secure_batch_v1")
    private var keyboardOverlayImageUri: String = ""
    private var appHeaderImageUri: String = ""

    private val pickKeyboardImageLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) {
            return@registerForActivityResult
        }
        persistImagePermission(uri)
        keyboardOverlayImageUri = uri.toString()
        updateImageStatus()
        status("Keyboard overlay image selected. Tap Save to apply.")
    }

    private val pickAppIconImageLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) {
            return@registerForActivityResult
        }
        persistImagePermission(uri)
        appHeaderImageUri = uri.toString()
        applyImageToView(binding.ivAppIconPreview, appHeaderImageUri)
        updateImageStatus()
        status("Custom app image selected. Tap Save to apply.")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupToolbar()
        setupThemeSpinner()
        setupAggregationProtocolSpinner()
        wireActions()
        lifecycleScope.launch {
            loadSettingsIntoForm()
            refreshMetrics()
        }
    }

    override fun onResume() {
        super.onResume()
        lifecycleScope.launch {
            refreshMetrics()
        }
    }

    private fun wireActions() {
        binding.btnSave.setOnClickListener {
            lifecycleScope.launch {
                val settings = settingsFromForm()
                if (settings.authEnabled && (settings.authKeyId.isBlank() || settings.authSecret.isBlank())) {
                    status(getString(R.string.auth_missing_fields))
                    return@launch
                }
                AppContainer.settingsRepository(this@MainActivity).save(settings)
                FederatedSyncScheduler.schedule(this@MainActivity, settings)
                if (!settings.federatedEnabled || !settings.autoSyncOnTypingBurst) {
                    TypingSyncCoordinator.reset(this@MainActivity)
                }
                if (binding.drawerLayout.isDrawerOpen(GravityCompat.START)) {
                    binding.drawerLayout.closeDrawer(GravityCompat.START)
                }
                status("Settings saved. Privacy and sync policy updated.")
                refreshMetrics()
            }
        }

        binding.btnSyncNow.setOnClickListener {
            lifecycleScope.launch {
                val settings = AppContainer.settingsRepository(this@MainActivity).getSettings()
                FederatedSyncScheduler.triggerNow(this@MainActivity, settings)
                status("Manual sync queued. Device will send model update only.")
                refreshMetrics()
            }
        }

        binding.btnOpenImeSettings.setOnClickListener {
            startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
        }

        binding.btnChooseKeyboard.setOnClickListener {
            val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showInputMethodPicker()
        }

        binding.btnExportReport.setOnClickListener {
            lifecycleScope.launch {
                exportReport()
            }
        }

        binding.btnPickKeyboardImage.setOnClickListener {
            pickKeyboardImageLauncher.launch(arrayOf("image/*"))
        }

        binding.btnClearKeyboardImage.setOnClickListener {
            keyboardOverlayImageUri = ""
            updateImageStatus()
            status("Keyboard overlay image cleared. Tap Save to apply.")
        }

        binding.btnPickAppImage.setOnClickListener {
            pickAppIconImageLauncher.launch(arrayOf("image/*"))
        }

        binding.btnClearAppImage.setOnClickListener {
            appHeaderImageUri = ""
            binding.ivAppIconPreview.setImageResource(android.R.drawable.sym_def_app_icon)
            updateImageStatus()
            status("Custom app image cleared. Tap Save to apply.")
        }
    }

    private fun setupToolbar() {
        binding.toolbarMain.setNavigationOnClickListener {
            binding.drawerLayout.openDrawer(GravityCompat.START)
        }
    }

    private fun setupThemeSpinner() {
        val entries = resources.getStringArray(R.array.keyboard_theme_entries).toList()
        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, entries)
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        binding.spinnerKeyboardTheme.adapter = adapter
    }

    private fun setupAggregationProtocolSpinner() {
        val entries = resources.getStringArray(R.array.aggregation_protocol_entries).toList()
        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, entries)
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        binding.spinnerAggregationProtocol.adapter = adapter
    }

    private suspend fun loadSettingsIntoForm() {
        val settings = AppContainer.settingsRepository(this).getSettings()
        binding.swFederated.isChecked = settings.federatedEnabled
        binding.swAutoPeriodicSync.isChecked = settings.autoPeriodicSync
        binding.swAutoTypingSync.isChecked = settings.autoSyncOnTypingBurst
        binding.swLocalOnly.isChecked = settings.localOnly
        binding.swChargingWifi.isChecked = settings.chargingWifiOnly
        binding.swDifferentialPrivacy.isChecked = settings.differentialPrivacy
        binding.swAuthEnabled.isChecked = settings.authEnabled
        binding.etServerUrl.setText(settings.serverUrl)
        binding.etAuthKeyId.setText(settings.authKeyId)
        binding.etAuthSecret.setText(settings.authSecret)
        binding.etSyncMinutes.setText(settings.syncIntervalMinutes.toString())
        binding.etTypingSyncWords.setText(settings.typingSyncWordThreshold.toString())

        keyboardOverlayImageUri = settings.keyboardOverlayImageUri
        appHeaderImageUri = settings.appHeaderImageUri
        binding.spinnerAggregationProtocol.setSelection(protocolSelectionForKey(settings.aggregationProtocol))
        binding.spinnerKeyboardTheme.setSelection(themeSelectionForKey(settings.keyboardTheme))
        applyImageToView(binding.ivAppIconPreview, appHeaderImageUri)
        updateImageStatus()
    }

    private suspend fun refreshMetrics() {
        val settings = AppContainer.settingsRepository(this).getSettings()
        val engine = AppContainer.suggestionEngine(this)
        val summary = engine.metricsSummary()
        val global = AppContainer.globalModelStore(this).load()

        val acceptancePct = if (summary.totalEvents == 0) 0f else summary.acceptanceRate * 100f
        val syncTime = if (global.lastSyncAt == 0L) "never" else java.text.DateFormat.getDateTimeInstance().format(global.lastSyncAt)
        val periodicPolicy = when {
            !settings.federatedEnabled -> "disabled"
            !settings.autoPeriodicSync -> "manual only"
            else -> "every ${settings.syncIntervalMinutes} min"
        }
        val typingPolicy = if (settings.federatedEnabled && settings.autoSyncOnTypingBurst) {
            "every ${settings.typingSyncWordThreshold} words"
        } else {
            "off"
        }
        val authPolicy = if (settings.authEnabled) {
            "enabled (${settings.authKeyId})"
        } else {
            "disabled"
        }

        binding.tvMetrics.text = buildString {
            append("Model version: ${global.version}, round: ${global.round}\n")
            append("Accepted updates: ${global.acceptedUpdates}, last sync: $syncTime\n")
            append("Periodic sync: $periodicPolicy\n")
            append("Typing-burst sync: $typingPolicy\n")
            append("Protocol: ${settings.aggregationProtocol}, auth: $authPolicy\n")
            append("Suggestion events: ${summary.totalEvents}\n")
            append("Accepted suggestions: ${summary.acceptedSuggestions} (${String.format("%.1f", acceptancePct)}%)\n")
            append("Avg suggestion latency: ${String.format("%.1f", summary.averageLatencyMs)} ms")
        }

        binding.tvStatus.text = "Status: Ready"
    }

    private fun settingsFromForm(): AppSettings {
        val intervalMinutes = binding.etSyncMinutes.text?.toString()?.trim()?.toIntOrNull()?.coerceIn(15, 24 * 60) ?: 480
        val typingThreshold = binding.etTypingSyncWords.text?.toString()?.trim()?.toIntOrNull()?.coerceIn(5, 200) ?: 25
        val url = binding.etServerUrl.text?.toString()?.trim().orEmpty().ifBlank { "http://10.0.2.2:8000/" }
        val aggregationProtocol = protocolKeyFromSelection(binding.spinnerAggregationProtocol.selectedItemPosition)
        val selectedTheme = themeKeyFromSelection(binding.spinnerKeyboardTheme.selectedItemPosition)
        return AppSettings(
            federatedEnabled = binding.swFederated.isChecked,
            autoPeriodicSync = binding.swAutoPeriodicSync.isChecked,
            autoSyncOnTypingBurst = binding.swAutoTypingSync.isChecked,
            localOnly = binding.swLocalOnly.isChecked,
            chargingWifiOnly = binding.swChargingWifi.isChecked,
            differentialPrivacy = binding.swDifferentialPrivacy.isChecked,
            syncIntervalMinutes = intervalMinutes,
            typingSyncWordThreshold = typingThreshold,
            serverUrl = if (url.endsWith('/')) url else "$url/",
            authEnabled = binding.swAuthEnabled.isChecked,
            authKeyId = binding.etAuthKeyId.text?.toString()?.trim().orEmpty(),
            authSecret = binding.etAuthSecret.text?.toString()?.trim().orEmpty(),
            aggregationProtocol = aggregationProtocol,
            keyboardTheme = selectedTheme,
            keyboardOverlayImageUri = keyboardOverlayImageUri,
            appHeaderImageUri = appHeaderImageUri,
        )
    }

    private suspend fun exportReport() {
        val settings = AppContainer.settingsRepository(this).getSettings()
        val summary = AppContainer.suggestionEngine(this).metricsSummary()
        val global = AppContainer.globalModelStore(this).load()

        val report = buildString {
            appendLine("Privacy-Preserving Keyboard Report")
            appendLine("Generated: ${java.text.DateFormat.getDateTimeInstance().format(System.currentTimeMillis())}")
            appendLine()
            appendLine("Policy")
            appendLine("- Federated enabled: ${settings.federatedEnabled}")
            appendLine("- Auto periodic sync: ${settings.autoPeriodicSync}")
            appendLine("- Periodic sync interval: ${settings.syncIntervalMinutes} minutes")
            appendLine("- Auto sync while typing: ${settings.autoSyncOnTypingBurst}")
            appendLine("- Typing words per sync batch: ${settings.typingSyncWordThreshold}")
            appendLine("- Local only: ${settings.localOnly}")
            appendLine("- Charging+Wi-Fi only: ${settings.chargingWifiOnly}")
            appendLine("- Differential privacy: ${settings.differentialPrivacy}")
            appendLine("- Server: ${settings.serverUrl}")
            appendLine("- Aggregation protocol: ${settings.aggregationProtocol}")
            appendLine("- Signed auth enabled: ${settings.authEnabled}")
            appendLine("- Auth key id: ${settings.authKeyId}")
            appendLine("- Keyboard theme: ${settings.keyboardTheme}")
            appendLine()
            appendLine("Model")
            appendLine("- Version: ${global.version}")
            appendLine("- Round: ${global.round}")
            appendLine("- Accepted update pushes: ${global.acceptedUpdates}")
            appendLine()
            appendLine("Suggestions")
            appendLine("- Events: ${summary.totalEvents}")
            appendLine("- Accepted: ${summary.acceptedSuggestions}")
            appendLine("- Acceptance rate: ${String.format("%.2f", summary.acceptanceRate * 100f)}%")
            appendLine("- Avg latency: ${String.format("%.2f", summary.averageLatencyMs)} ms")
            appendLine()
            appendLine("Privacy statement: Raw typed text never leaves this device. Only model updates are transmitted.")
        }

        val share = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Private Keyboard FL Report")
            putExtra(Intent.EXTRA_TEXT, report)
        }
        startActivity(Intent.createChooser(share, "Share report"))
    }

    private fun status(message: String) {
        binding.tvStatus.text = "Status: $message"
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private fun themeSelectionForKey(theme: String): Int {
        val index = themeKeys.indexOf(theme.trim().lowercase())
        return if (index >= 0) index else 0
    }

    private fun themeKeyFromSelection(position: Int): String {
        return themeKeys.getOrElse(position) { "ocean" }
    }

    private fun protocolSelectionForKey(protocol: String): Int {
        val index = protocolKeys.indexOf(protocol.trim().lowercase())
        return if (index >= 0) index else 0
    }

    private fun protocolKeyFromSelection(position: Int): String {
        return protocolKeys.getOrElse(position) { "stream_fedavg_v1" }
    }

    private fun persistImagePermission(uri: Uri) {
        runCatching {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private fun updateImageStatus() {
        val keyboardSet = keyboardOverlayImageUri.isNotBlank()
        val appSet = appHeaderImageUri.isNotBlank()
        binding.tvImageStatus.text = when {
            keyboardSet && appSet -> getString(R.string.image_status_both)
            keyboardSet || appSet -> getString(R.string.image_status_partial)
            else -> getString(R.string.image_status_none)
        }
    }

    private fun applyImageToView(target: ImageView, uriString: String) {
        if (uriString.isBlank()) {
            target.setImageResource(android.R.drawable.sym_def_app_icon)
            return
        }
        val loaded = runCatching {
            target.setImageURI(Uri.parse(uriString))
        }.isSuccess
        if (!loaded) {
            target.setImageResource(android.R.drawable.sym_def_app_icon)
        }
    }
}
