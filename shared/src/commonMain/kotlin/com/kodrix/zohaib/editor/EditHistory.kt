package com.kodrix.zohaib.editor

/** Undo and redo for one open file. Typing within a word is undone as one step. */
class EditHistory(private val limit: Int = 200) {
    data class Step(val text: String, val cursor: Int)

    private val past = ArrayDeque<Step>()
    private val future = ArrayDeque<Step>()
    private var lastEditEnd = -1

    val canUndo: Boolean get() = past.isNotEmpty()
    val canRedo: Boolean get() = future.isNotEmpty()

    /** Call with the state before and after an edit. */
    fun record(before: Step, after: Step) {
        if (before.text == after.text) return
        future.clear()
        val typed = after.text.length == before.text.length + 1 && after.cursor == before.cursor + 1
        val continues = typed && before.cursor == lastEditEnd && after.text[after.cursor - 1].isLetterOrDigit()
        if (!continues) {
            past.addLast(before)
            // Big files keep fewer steps, so the history can't fill the memory.
            val room = if (after.text.length > 100_000) 20 else limit
            while (past.size > room) past.removeFirst()
        }
        lastEditEnd = if (typed) after.cursor else -1
    }

    fun undo(current: Step): Step? = past.removeLastOrNull()?.also { future.addLast(current); lastEditEnd = -1 }

    fun redo(current: Step): Step? = future.removeLastOrNull()?.also { past.addLast(current); lastEditEnd = -1 }
}
