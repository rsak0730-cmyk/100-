package com.aegisvault.app.ui.screens.viewer

import android.graphics.Bitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aegisvault.app.core.media.PdfPageRenderer
import com.aegisvault.app.core.security.VaultSession
import com.aegisvault.app.di.AppContainer
import com.aegisvault.app.domain.model.VaultItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Loads decrypted media into memory for the full-screen viewer.
 *
 * Videos are handled directly by ExoPlayer + EncryptedStreamDataSource, so this
 * ViewModel owns images and PDFs only.
 *
 * ## Why the PDF renderer lives here rather than in the composable
 *
 * It holds an open file descriptor and a native `PdfRenderer`. Both must be
 * released exactly once, on a lifecycle the composition cannot guarantee — a
 * config change or a back-press would leak a descriptor, and a leaked descriptor
 * keeps the unlinked scratch file's pages on disk. `onCleared` is the one hook
 * that always runs.
 */
class ViewerViewModel(private val container: AppContainer) : ViewModel() {

    sealed interface State {
        data object Idle : State
        data object Loading : State

        /** An image decoded for the pinch-to-zoom stage. */
        data class Ready(val bitmap: Bitmap, val bytes: Int) : State

        /**
         * A PDF opened for page rendering.
         *
         * Carries the live renderer plus the first page so the composable can draw
         * immediately instead of showing a spinner it would have to dismiss.
         */
        data class PdfReady(
            val renderer: PdfPageRenderer,
            val pageCount: Int,
            val firstPage: Bitmap,
            val bytes: Int,
        ) : State

        data class Error(val message: String) : State
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    private val session: VaultSession = container.session

    /** Which page the viewer is showing; kept here so a recomposition keeps it. */
    private val _page = MutableStateFlow(0)
    val page: StateFlow<Int> = _page.asStateFlow()

    fun load(item: VaultItem) {
        when (item.category) {
            com.aegisvault.app.domain.model.VaultCategory.PHOTOS -> loadImage(item)
            com.aegisvault.app.domain.model.VaultCategory.DOCS -> loadPdf(item)
            else -> _state.value = State.Error("This file type has no in-app preview")
        }
    }

    private fun loadImage(item: VaultItem) {
        val keys = session.keysOrNull() ?: run {
            _state.value = State.Error("Vault is locked")
            return
        }
        // One full-size bitmap at a time: the viewer pages/slideshows images
        // through this single state, so recycle the previous decode first.
        (_state.value as? State.Ready)?.bitmap?.let { previous ->
            if (!previous.isRecycled) previous.recycle()
        }
        _state.value = State.Loading
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    // Split photos/PDFs reassemble through the same fail-closed
                    // grouping as downloads; a broken group errors instead
                    // of showing part 1 as the whole image.
                    val parts = container.repository.splitGroupOf(item)
                    container.imageLoader.load(
                        parts = parts.map { it.payloadPart() },
                        aesKey = keys.aesKey,
                    ).getOrThrow()
                }
            }
            _state.value = result.fold(
                onSuccess = { State.Ready(it.bitmap, it.bytes) },
                onFailure = { State.Error(it.message ?: "Could not decrypt this image") },
            )
        }
    }

    /**
     * Decrypts the PDF and opens a renderer.
     *
     * The plaintext byte array is handed to [PdfPageRenderer.open], which writes
     * it to an unlinked scratch file and zeroes the array. Nothing here keeps a
     * reference to it.
     */
    private fun loadPdf(item: VaultItem) {
        // A PDF that is not really a PDF (wrong extension, HTML renamed) must not
        // produce a renderer that fails on first page draw.
        val isPdf = item.mimeType.equals("application/pdf", ignoreCase = true) ||
            item.displayName.endsWith(".pdf", ignoreCase = true)
        if (!isPdf) {
            _state.value = State.Error("This document has no in-app preview")
            return
        }

        val keys = session.keysOrNull() ?: run {
            _state.value = State.Error("Vault is locked")
            return
        }
        _state.value = State.Loading

        viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                runCatching {
                    val parts = container.repository.splitGroupOf(item)
                    PdfPageRenderer.checkSize(parts.sumOf { it.effectivePlainSizeBytes })
                    val plain = container.imageLoader.loadPlainBytes(
                        parts = parts.map { it.payloadPart() },
                        aesKey = keys.aesKey,
                        maxBytes = PdfPageRenderer.MAX_DOCUMENT_BYTES,
                    ).getOrThrow()

                    val bytes = plain.size
                    // open() takes ownership of `plain` and wipes it.
                    val renderer = PdfPageRenderer.open(plain, container.cacheDirForScratch())
                        ?: throw IllegalStateException("This PDF could not be opened")
                    val first = renderer.renderPage(0, FIRST_PAGE_WIDTH_PX)
                        ?: throw IllegalStateException("This PDF has no renderable pages")
                    Triple(renderer, first, bytes)
                }
            }

            _state.value = outcome.fold(
                onSuccess = { (renderer, first, bytes) ->
                    _page.value = 0
                    State.PdfReady(renderer, renderer.pageCount, first, bytes)
                },
                onFailure = {
                    State.Error(it.message ?: "Could not open this document")
                },
            )
        }
    }

    /**
     * Renders [index] and swaps it into the state, recycling the page it replaces.
     *
     * Rendering happens off the main thread; a landscape page at 2048 px can take
     * ~100 ms and would drop frames if drawn inline.
     */
    fun showPage(index: Int) {
        val current = _state.value as? State.PdfReady ?: return
        if (index !in 0 until current.pageCount) return
        if (index == _page.value) return

        viewModelScope.launch {
            val bitmap = withContext(Dispatchers.IO) {
                current.renderer.renderPage(index, FIRST_PAGE_WIDTH_PX)
            } ?: return@launch

            val previous = (_state.value as? State.PdfReady)?.firstPage
            if (previous != null && previous !== bitmap && !previous.isRecycled) {
                previous.recycle()
            }
            _page.value = index
            _state.value = current.copy(firstPage = bitmap)
        }
    }

    /**
     * Tears down the current viewer state.
     *
     * Bitmaps are recycled *and* the renderer is closed, because for a PDF the
     * renderer owns the unlinked file descriptor — recycling the bitmap alone
     * would leave the document on disk.
     */
    fun clear() {
        when (val current = _state.value) {
            is State.Ready -> if (!current.bitmap.isRecycled) current.bitmap.recycle()

            is State.PdfReady -> {
                if (!current.firstPage.isRecycled) current.firstPage.recycle()
                current.renderer.close()
            }

            else -> Unit
        }
        _page.value = 0
        _state.value = State.Idle
    }

    override fun onCleared() {
        clear()
        super.onCleared()
    }

    private companion object {
        /**
         * Render width in pixels.
         *
         * 1080 matches a Galaxy A14's FHD+ width, so a portrait page fills the
         * screen at 1× zoom without upscaling artefacts; a narrower device
         * downscales, which is free.
         */
        const val FIRST_PAGE_WIDTH_PX = 1080
    }
}
