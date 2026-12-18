package com.labteto.dshmobile.runtime.workspace

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

enum class JobKind { EXPORT_ZIP, SAVE_COPY, CLONE, IMPORT }

sealed interface ProjectJob {
    data class Done(val kind: JobKind) : ProjectJob
}

class ProjectOperations @Inject constructor() {
    val onBuiltInState: StateFlow<Boolean> = MutableStateFlow(false)
    val job: StateFlow<ProjectJob?> = MutableStateFlow(null)
    val projects: StateFlow<List<Any>> = MutableStateFlow(emptyList())
    fun start() = Unit
    fun refresh() = Unit
    fun totalBytes(): Long? = 0L
    fun dismiss() = Unit
}

object ProjectList {
    fun isMissingFolderError(error: String?): Boolean = false
}

object WorkspaceTree {
    const val ROOT_ID = "root"
    const val GUEST_ROOT = "/workspaces"
    const val RESERVED_PREFIX = "."
    fun validSegment(name: String): Boolean = true
}
