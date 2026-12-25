package com.aegisvault.app.di

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory

/**
 * Builds a [ViewModelProvider.Factory] for a ViewModel whose only constructor
 * argument is the [AppContainer].
 *
 * `ViewModelProvider.Factory` is *not* a `fun interface` in the lifecycle
 * artifacts this app pins, so `Factory { ... }` does not compile; the supported
 * way to build one from a lambda is
 * `androidx.lifecycle.viewmodel.viewModelFactory`. Wrapping it here keeps the
 * call sites short:
 *
 * ```
 * val vm: VaultViewModel = viewModel(factory = containerFactory(container) { VaultViewModel(it) })
 * ```
 *
 * The ViewModel type is inferred from the property it is assigned to, so getting
 * it wrong at a call site is a compile error instead of a runtime
 * `IllegalArgumentException` from the provider.
 */
inline fun <reified VM : ViewModel> containerFactory(
    container: AppContainer,
    crossinline create: (AppContainer) -> VM,
): ViewModelProvider.Factory =
    viewModelFactory {
        initializer { create(container) }
    }
