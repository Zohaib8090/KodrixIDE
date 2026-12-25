package com.kodrix.zohaib.agent

/** What the IDE around the agent can do. The Android app implements it; every method answers with text for the model. */
interface KodrixApp {
    /** Facts about this device and app that the model can't guess, such as the installed runtimes. */
    fun environment(): String
    fun projectNames(): List<String>
    suspend fun packages(action: String, name: String, version: String, onOutput: (String) -> Unit): String
    suspend fun checkPage(url: String): String
    suspend fun openPreview(url: String): String
    suspend fun terminal(): String
}
