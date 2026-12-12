package com.example.videodownloader.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.videodownloader.data.DownloadRepository
import com.example.videodownloader.data.LinkValidator
import com.example.videodownloader.data.SettingsRepository
import com.example.videodownloader.model.DownloadError
import com.example.videodownloader.model.DownloadState
import com.example.videodownloader.service.DownloadService
import com.example.videodownloader.util.NetworkUtil
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Single screen, single source of truth for the UI.
 *
 * The download state itself is owned by [DownloadRepository] (so the
 * foreground service and this ViewModel see the same StateFlow). The
 * ViewModel layers on top:
 *  - the text in the link box,
 *  - the Auto-download switch (persisted via [SettingsRepository]),
 *  - local validation errors that never reach the engine (empty / unsupported),
 *  - one-shot engine-update toasts.
 *
 * Blueprint section 5 states are surfaced unchanged: Idle, Fetching,
 * Downloading, Saving, Success, Error.
 */
class DownloadViewModel(application: Application) : AndroidViewModel(application) {

    private val settings = SettingsRepository(application)
    private val appContext = application.applicationContext

    private val _urlText = MutableStateFlow("")
    val urlText: StateFlow<String> = _urlText.asStateFlow()

    val autoDownload: StateFlow<Boolean> = settings.autoDownload
        .stateIn(viewModelScope, SharingStarted.Eagerly, true)

    /** A validation error shown locally, never sent to the engine. */
    private val _localError = MutableStateFlow<String?>(null)

    /** One-shot message for the Update-engine menu action. */
    private val _engineMessage = MutableStateFlow<String?>(null)
    val engineMessage: StateFlow<String?> = _engineMessage.asStateFlow()

    val engineVersion: StateFlow<String> = DownloadRepository.engineVersion
    val isUpdatingEngine: StateFlow<Boolean> = DownloadRepository.isUpdatingEngine

    val downloadState: StateFlow<DownloadState> =
        combine(DownloadRepository.state, _localError) { repo, localErr ->
            // A local validation error only shows when the engine itself is
            // idle — once a real download starts, the engine's state wins.
            if (localErr != null && repo is DownloadState.Idle) {
                DownloadState.Error(localErr)
            } else {
                repo
            }
        }.stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5_000),
            DownloadState.Idle,
        )

    // --- Inputs from the screen ------------------------------------------

    fun onUrlTextChange(text: String) {
        _urlText.value = text
        _localError.value = null
        // If the engine is showing a terminal Success / Error, clear it so
        // the progress area hides as soon as the user edits the box.
        val current = DownloadRepository.state.value
        if (current is DownloadState.Success || current is DownloadState.Error) {
            DownloadRepository.resetState()
        }
    }

    /** Fills the box from whatever the activity read off the clipboard. */
    fun paste(text: String) {
        if (text.isNotBlank()) onUrlTextChange(text.trim())
    }

    /**
     * Blueprint F1: pull the first URL out of the box, reject unsupported
     * links with a clear message. Blueprint F3: one download at a time.
     */
    fun downloadVideo() {
        _localError.value = null
        val text = _urlText.value

        if (text.isBlank()) {
            _localError.value = DownloadError.InvalidLink.message
            return
        }
        val url = LinkValidator.extractUrl(text)
        if (url == null) {
            _localError.value = DownloadError.InvalidLink.message
            return
        }
        if (!LinkValidator.isSupportedUrl(url)) {
            _localError.value = DownloadError.UnsupportedSite.message
            return
        }
        if (DownloadRepository.isBusy()) {
            _localError.value = "Please wait for the current download"
            return
        }
        if (!NetworkUtil.isOnline(appContext)) {
            _localError.value = DownloadError.NoInternet.message
            return
        }
        // Hand off to the foreground service so the download survives the
        // user leaving the app.
        DownloadService.start(appContext, LinkValidator.normalizeUrl(url))
    }

    fun retryDownload() {
        clearTerminalState()
        downloadVideo()
    }

    fun cancelDownload() {
        DownloadRepository.cancel()
    }

    /** Hide the success / error area. */
    fun clearTerminalState() {
        DownloadRepository.resetState()
        _localError.value = null
    }

    fun setAutoDownload(value: Boolean) {
        viewModelScope.launch { settings.setAutoDownload(value) }
    }

    fun updateEngine() {
        if (DownloadRepository.isUpdatingEngine.value) return
        viewModelScope.launch {
            val msg = DownloadRepository.updateEngine(appContext)
            _engineMessage.value = msg
        }
    }

    fun consumeEngineMessage() {
        _engineMessage.value = null
    }

    /**
     * Blueprint F2: the activity noticed a supported link on the clipboard.
     * Fill the box; if Auto-download is on, also kick off the download.
     * Save the link so we never download the same one twice.
     */
    fun onClipboardLink(link: String) {
        if (!LinkValidator.isSupportedUrl(link)) return
        val normalized = LinkValidator.normalizeUrl(link)
        viewModelScope.launch {
            val last = settings.lastHandledLink.first()
            if (last == normalized || last == link) return@launch

            _localError.value = null
            _urlText.value = normalized

            val auto = settings.autoDownload.first()
            if (auto && !DownloadRepository.isBusy()) {
                if (!NetworkUtil.isOnline(appContext)) {
                    _localError.value = DownloadError.NoInternet.message
                    return@launch
                }
                settings.setLastHandledLink(normalized)
                DownloadService.start(appContext, normalized)
            } else {
                settings.setLastHandledLink(normalized)
            }
        }
    }
}
