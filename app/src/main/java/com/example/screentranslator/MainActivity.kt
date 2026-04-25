package com.example.screentranslator

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.example.screentranslator.databinding.ActivityMainBinding
import com.google.mlkit.nl.translate.TranslateLanguage
import java.util.Locale

class MainActivity : AppCompatActivity() {

    companion object {
        private const val PREFS_NAME = "translator_prefs"
        private const val PREF_SOURCE_LANGUAGE = "pref_source_language"
        private const val PREF_TARGET_LANGUAGE = "pref_target_language"
    }

    private lateinit var binding: ActivityMainBinding
    private lateinit var projectionManager: MediaProjectionManager

    private var projectionResultCode: Int? = null
    private var projectionData: Intent? = null

    private val languageOptions: List<LanguageOption> by lazy {
        TranslateLanguage.getAllLanguages()
            .mapNotNull { code ->
                val normalizedCode = code.lowercase(Locale.ROOT)
                val label = Locale(normalizedCode).getDisplayLanguage(Locale.getDefault())
                if (label.isBlank()) {
                    null
                } else {
                    LanguageOption(
                        label = label.replaceFirstChar { it.titlecase(Locale.getDefault()) },
                        code = normalizedCode
                    )
                }
            }
            .distinctBy { it.code }
            .sortedBy { it.label }
    }

    private val languageByLabel: Map<String, String> by lazy {
        languageOptions.associate { it.label to it.code }
    }

    private var selectedSourceLanguage = TranslateLanguage.ENGLISH
    private var selectedTargetLanguage = TranslateLanguage.SPANISH

    private val overlayPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            refreshPermissionState()
        }

    private val mediaProjectionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK && result.data != null) {
                projectionResultCode = result.resultCode
                projectionData = result.data
                Toast.makeText(this, "Screen capture permission granted", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "Screen capture permission denied", Toast.LENGTH_SHORT).show()
            }
            refreshPermissionState()
        }

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        projectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        ensureNotificationPermission()
        loadSavedLanguages()

        binding.grantOverlayButton.setOnClickListener { requestOverlayPermission() }
        binding.grantCaptureButton.setOnClickListener { requestMediaProjectionPermission() }
        binding.startServiceButton.setOnClickListener { startTranslationService() }
        binding.stopServiceButton.setOnClickListener { stopTranslationService() }
        binding.swapLanguagesButton.setOnClickListener { swapLanguages() }

        setupLanguagePickers()
        refreshPermissionState()
        updateLastUsedPairSubtitle()
    }

    private fun ensureNotificationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val permission = android.Manifest.permission.POST_NOTIFICATIONS
        if (ContextCompat.checkSelfPermission(this, permission) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            return
        }
        notificationPermissionLauncher.launch(permission)
    }

    override fun onResume() {
        super.onResume()
        refreshPermissionState()
    }

    private fun requestOverlayPermission() {
        if (Settings.canDrawOverlays(this)) {
            refreshPermissionState()
            return
        }

        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:$packageName")
        )
        overlayPermissionLauncher.launch(intent)
    }

    private fun requestMediaProjectionPermission() {
        val captureIntent = projectionManager.createScreenCaptureIntent()
        mediaProjectionLauncher.launch(captureIntent)
    }

    private fun startTranslationService() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Please grant overlay permission first", Toast.LENGTH_SHORT).show()
            return
        }

        val data = projectionData
        val resultCode = projectionResultCode
        if (data == null || resultCode == null) {
            Toast.makeText(this, "Please grant screen capture permission first", Toast.LENGTH_SHORT).show()
            return
        }

        val serviceIntent = Intent(this, ScreenTranslationService::class.java).apply {
            action = ScreenTranslationService.ACTION_START
            putExtra(ScreenTranslationService.EXTRA_RESULT_CODE, resultCode)
            putExtra(ScreenTranslationService.EXTRA_RESULT_DATA, data)
            putExtra(ScreenTranslationService.EXTRA_SOURCE_LANGUAGE, selectedSourceLanguage)
            putExtra(ScreenTranslationService.EXTRA_TARGET_LANGUAGE, selectedTargetLanguage)
        }

        ContextCompat.startForegroundService(this, serviceIntent)
        Toast.makeText(this, "Translator service started", Toast.LENGTH_SHORT).show()
    }

    private fun stopTranslationService() {
        val serviceIntent = Intent(this, ScreenTranslationService::class.java).apply {
            action = ScreenTranslationService.ACTION_STOP
        }
        startService(serviceIntent)
        Toast.makeText(this, "Translator service stopped", Toast.LENGTH_SHORT).show()
    }

    private fun refreshPermissionState() {
        val hasOverlay = Settings.canDrawOverlays(this)
        val hasProjection = projectionData != null && projectionResultCode == Activity.RESULT_OK

        binding.overlayStatus.text = if (hasOverlay) getString(R.string.status_granted) else getString(R.string.status_not_granted)
        binding.captureStatus.text = if (hasProjection) getString(R.string.status_granted) else getString(R.string.status_not_granted)

        binding.startServiceButton.isEnabled = hasOverlay && hasProjection
    }

    private fun setupLanguagePickers() {
        val labels = languageOptions.map { it.label }
        val adapter = ArrayAdapter(this, android.R.layout.simple_dropdown_item_1line, labels)

        binding.sourceLanguageDropdown.apply {
            setAdapter(adapter)
            threshold = 1
            setOnClickListener { showDropDown() }
            setOnFocusChangeListener { _, hasFocus -> if (hasFocus) showDropDown() }
        }

        binding.targetLanguageDropdown.apply {
            setAdapter(adapter)
            threshold = 1
            setOnClickListener { showDropDown() }
            setOnFocusChangeListener { _, hasFocus -> if (hasFocus) showDropDown() }
        }

        setLanguageTextFields()

        binding.sourceLanguageDropdown.setOnItemClickListener { _, _, position, _ ->
            val selectedLabel = adapter.getItem(position) ?: return@setOnItemClickListener
            selectedSourceLanguage = languageByLabel[selectedLabel] ?: selectedSourceLanguage
            saveLanguages()
            updateLastUsedPairSubtitle()
        }

        binding.targetLanguageDropdown.setOnItemClickListener { _, _, position, _ ->
            val selectedLabel = adapter.getItem(position) ?: return@setOnItemClickListener
            selectedTargetLanguage = languageByLabel[selectedLabel] ?: selectedTargetLanguage
            saveLanguages()
            updateLastUsedPairSubtitle()
        }
    }

    private fun swapLanguages() {
        val source = selectedSourceLanguage
        selectedSourceLanguage = selectedTargetLanguage
        selectedTargetLanguage = source
        setLanguageTextFields()
        saveLanguages()
        updateLastUsedPairSubtitle()
    }

    private fun setLanguageTextFields() {
        val sourceLabel = languageOptions.firstOrNull { it.code == selectedSourceLanguage }?.label
            ?: getString(R.string.unknown_language)
        val targetLabel = languageOptions.firstOrNull { it.code == selectedTargetLanguage }?.label
            ?: getString(R.string.unknown_language)

        binding.sourceLanguageDropdown.setText(sourceLabel, false)
        binding.targetLanguageDropdown.setText(targetLabel, false)
    }

    private fun updateLastUsedPairSubtitle() {
        val sourceLabel = languageOptions.firstOrNull { it.code == selectedSourceLanguage }?.label
            ?: getString(R.string.unknown_language)
        val targetLabel = languageOptions.firstOrNull { it.code == selectedTargetLanguage }?.label
            ?: getString(R.string.unknown_language)

        binding.lastUsedPairText.text = getString(
            R.string.last_used_pair_template,
            sourceLabel,
            targetLabel
        )
    }

    private fun loadSavedLanguages() {
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val savedSource = prefs.getString(PREF_SOURCE_LANGUAGE, TranslateLanguage.ENGLISH)
        val savedTarget = prefs.getString(PREF_TARGET_LANGUAGE, TranslateLanguage.SPANISH)

        selectedSourceLanguage = if (languageOptions.any { it.code == savedSource }) {
            savedSource ?: TranslateLanguage.ENGLISH
        } else {
            TranslateLanguage.ENGLISH
        }

        selectedTargetLanguage = if (languageOptions.any { it.code == savedTarget }) {
            savedTarget ?: TranslateLanguage.SPANISH
        } else {
            TranslateLanguage.SPANISH
        }
    }

    private fun saveLanguages() {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(PREF_SOURCE_LANGUAGE, selectedSourceLanguage)
            .putString(PREF_TARGET_LANGUAGE, selectedTargetLanguage)
            .apply()
    }
}

private data class LanguageOption(
    val label: String,
    val code: String
)
