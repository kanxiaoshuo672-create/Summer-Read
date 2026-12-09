package com.dsh.watchreader.viewmodel

import androidx.lifecycle.ViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal class UploadViewModel : ViewModel() {
    data class State(
        val host: String? = null, val token: String? = null, val running: Boolean = false,
        val received: Int = 0, val transferring: Boolean = false, val saved: Boolean = false,
        val pendingExit: Boolean = false, val progress: Float = 0f, val fileName: String = "",
    )

    private val mutableState = MutableStateFlow(State())
    val state = mutableState.asStateFlow()
    private val current get() = state.value
    private var lastProgressAt = 0L
    private var lastPercent = -1

    fun connection(host: String?, token: String?, running: Boolean, received: Int?) {
        mutableState.value = current.copy(host = host, token = token, running = running,
            received = received ?: current.received)
    }

    fun started(name: String?) {
        lastProgressAt = 0
        lastPercent = -1
        mutableState.value = current.copy(transferring = true, saved = false, pendingExit = false,
            progress = .05f, fileName = name.orEmpty())
    }

    fun progress(name: String?, progress: Float, now: Long) {
        val next = progress.coerceIn(.05f, .99f)
        val percent = Math.round(next * 100)
        if (percent == lastPercent && now - lastProgressAt < 250) return
        lastProgressAt = now
        lastPercent = percent
        mutableState.value = current.copy(transferring = true, progress = next,
            fileName = name?.takeIf { it.isNotEmpty() } ?: current.fileName)
    }

    fun saved(name: String?, count: Int?) {
        mutableState.value = current.copy(transferring = false, saved = true, pendingExit = false,
            progress = 1f, fileName = name?.takeIf { it.isNotEmpty() } ?: current.fileName,
            received = count ?: current.received + 1)
    }

    fun reset() {
        mutableState.value = current.copy(transferring = false, saved = false, pendingExit = false,
            progress = 0f, fileName = "")
    }

    fun pendingExit(value: Boolean) { mutableState.value = current.copy(pendingExit = value) }
}
