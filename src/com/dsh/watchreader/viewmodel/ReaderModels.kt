package com.dsh.watchreader.viewmodel

import com.dsh.watchreader.viewmodel.model
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner

/** The owner determines the lifetime. Constructors run only on a cache miss. */
internal inline fun <reified T : ViewModel> ViewModelStoreOwner.model(noinline create: () -> T): T =
    ViewModelProvider(this, ReaderModelFactory(T::class.java, create))[T::class.java]

internal class ReaderModelFactory<T : ViewModel>(
    private val type: Class<T>,
    private val constructor: () -> T,
) : ViewModelProvider.Factory {
    override fun <M : ViewModel> create(modelClass: Class<M>): M {
        require(modelClass == type) { "Unsupported ViewModel: ${modelClass.name}" }
        return checkNotNull(modelClass.cast(constructor()))
    }
}

/** Owned by a custom screen, dialog, or one open book. */
internal class ReaderModelStore : ViewModelStoreOwner {
    override val viewModelStore = ViewModelStore()
    fun clear() = viewModelStore.clear()
}
