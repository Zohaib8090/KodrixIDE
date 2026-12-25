package com.kodrix.zohaib.viewmodel

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * A value that a text field shows. A flow reaches the screen a moment late, and a field that is
 * drawn with older text while someone types fast loses or swaps letters. Text fields read
 * [shown], which is never late; everything else can follow [flow].
 */
class TypedState<T>(initial: T) {
    private val changes = MutableStateFlow(initial)
    val flow = changes.asStateFlow()

    var shown by mutableStateOf(initial)
        private set

    var value: T
        get() = changes.value
        set(new) {
            changes.value = new
            shown = new
        }
}
