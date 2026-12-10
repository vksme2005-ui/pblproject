package com.twinview.app.ui.common

import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.twinview.app.TwinViewApp
import com.twinview.app.core.di.AppContainer
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

val Fragment.container: AppContainer get() = (requireActivity().application as TwinViewApp).container

/**
 * `by appViewModels { c, handle -> MyViewModel(c.repo, handle) }` - fragment arguments are
 * available in [SavedStateHandle] under their argument names.
 */
inline fun <reified VM : ViewModel> Fragment.appViewModels(
    noinline create: (AppContainer, SavedStateHandle) -> VM,
): Lazy<VM> = viewModels {
    viewModelFactory {
        initializer {
            val app = this[androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY] as TwinViewApp
            create(app.container, createSavedStateHandle())
        }
    }
}

/** Collects [flow] only while the view is at least STARTED. */
fun <T> LifecycleOwner.collectWhileStarted(flow: Flow<T>, action: suspend (T) -> Unit) {
    lifecycleScope.launch {
        repeatOnLifecycle(Lifecycle.State.STARTED) { flow.collect { action(it) } }
    }
}
