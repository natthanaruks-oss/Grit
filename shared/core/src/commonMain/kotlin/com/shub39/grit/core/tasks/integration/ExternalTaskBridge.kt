/*
 * Copyright (C) 2026  Shubham Gorai
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */
package com.shub39.grit.core.tasks.integration

import com.shub39.grit.core.tasks.Category
import com.shub39.grit.core.tasks.CategoryColors
import com.shub39.grit.core.tasks.Task
import com.shub39.grit.core.tasks.TaskRepo
import kotlinx.datetime.LocalDateTime

/**
 * A task supplied by another module while remaining a normal Grit task.
 *
 * Grit's existing task UI, reminders, notifications, reordering, completion actions and widgets
 * remain the only interaction layer. No parallel task screen is introduced.
 */
data class ExternalTaskDraft(
    val source: String,
    val externalId: String,
    val title: String,
    val reminder: LocalDateTime? = null,
    val completed: Boolean? = null,
    val categoryName: String = "Training",
    val categoryColor: String = CategoryColors.GREEN.color,
    /** False keeps a user's title or reminder edits after the first import. */
    val overwriteUserFields: Boolean = false,
)

/** Result of importing an external task into Grit's existing task repository. */
data class ExternalTaskImportResult(
    val task: Task,
    val created: Boolean,
    val categoryCreated: Boolean,
)

/**
 * Imports external plans into the existing Grit task engine without changing Task schema or UI.
 *
 * External IDs are mapped to deterministic negative Long IDs. Grit-generated rows use the normal
 * database-generated ID path (id = 0), so imported rows stay in a separate ID namespace and can be
 * updated idempotently without exposing technical markers in the task title.
 */
class ExternalTaskBridge(private val taskRepo: TaskRepo) {
    suspend fun upsert(draft: ExternalTaskDraft): ExternalTaskImportResult {
        validate(draft)

        val categories = taskRepo.getCategories()
        val categoryId = stableExternalId("category", draft.source, draft.categoryName)
        val existingCategory = categories.firstOrNull { it.id == categoryId }
        val category =
            existingCategory
                ?: Category(
                        id = categoryId,
                        name = draft.categoryName.trim(),
                        index = (categories.maxOfOrNull { it.index } ?: -1) + 1,
                        color = draft.categoryColor,
                    )
                    .also { taskRepo.upsertCategory(it) }

        val taskId = stableExternalId("task", draft.source, draft.externalId)
        val existing = taskRepo.getTaskById(taskId)
        val tasksInCategory = taskRepo.getTasks().filter { it.categoryId == category.id }

        val task =
            if (existing == null) {
                Task(
                    id = taskId,
                    categoryId = category.id,
                    title = draft.title.trim(),
                    index = (tasksInCategory.maxOfOrNull { it.index } ?: -1) + 1,
                    status = draft.completed ?: false,
                    reminder = draft.reminder,
                )
            } else {
                existing.copy(
                    categoryId = category.id,
                    title = if (draft.overwriteUserFields) draft.title.trim() else existing.title,
                    reminder = if (draft.overwriteUserFields) draft.reminder else existing.reminder,
                    status = draft.completed ?: existing.status,
                )
            }

        taskRepo.upsertTask(task)
        return ExternalTaskImportResult(
            task = task,
            created = existing == null,
            categoryCreated = existingCategory == null,
        )
    }

    suspend fun upsertAll(drafts: List<ExternalTaskDraft>): List<ExternalTaskImportResult> =
        drafts.map { upsert(it) }

    /**
     * Synchronizes a complete source snapshot. Missing imported tasks are removed only from this
     * source/category namespace. User-created tasks are never pruned.
     */
    suspend fun syncSnapshot(
        drafts: List<ExternalTaskDraft>,
        source: String,
        categoryName: String = "Training",
        pruneMissing: Boolean = false,
    ): List<ExternalTaskImportResult> {
        require(source.isNotBlank()) { "source must not be blank" }
        require(drafts.all { it.source == source && it.categoryName == categoryName }) {
            "Every draft must match the snapshot source and category"
        }

        val results = upsertAll(drafts)
        if (pruneMissing) {
            val categoryId = stableExternalId("category", source, categoryName)
            val retained =
                drafts.mapTo(mutableSetOf()) { stableExternalId("task", source, it.externalId) }
            taskRepo
                .getTasks()
                .asSequence()
                .filter { it.categoryId == categoryId && it.id < 0L && it.id !in retained }
                .forEach { taskRepo.deleteTask(it) }
        }
        return results
    }

    suspend fun setCompleted(source: String, externalId: String, completed: Boolean): Task? {
        val id = stableExternalId("task", source, externalId)
        val existing = taskRepo.getTaskById(id) ?: return null
        return existing.copy(status = completed).also { taskRepo.upsertTask(it) }
    }

    suspend fun reschedule(source: String, externalId: String, reminder: LocalDateTime?): Task? {
        val id = stableExternalId("task", source, externalId)
        val existing = taskRepo.getTaskById(id) ?: return null
        return existing.copy(reminder = reminder).also { taskRepo.upsertTask(it) }
    }

    suspend fun delete(source: String, externalId: String): Boolean {
        val id = stableExternalId("task", source, externalId)
        val existing = taskRepo.getTaskById(id) ?: return false
        taskRepo.deleteTask(existing)
        return true
    }

    fun taskId(source: String, externalId: String): Long =
        stableExternalId("task", source, externalId)

    fun categoryId(source: String, categoryName: String): Long =
        stableExternalId("category", source, categoryName)

    private fun validate(draft: ExternalTaskDraft) {
        require(draft.source.isNotBlank()) { "source must not be blank" }
        require(draft.externalId.isNotBlank()) { "externalId must not be blank" }
        require(draft.title.isNotBlank()) { "title must not be blank" }
        require(draft.categoryName.isNotBlank()) { "categoryName must not be blank" }
    }
}

/** Stable FNV-1a mapping into the negative Long namespace. */
internal fun stableExternalId(vararg parts: String): Long {
    val value = parts.joinToString(separator = "\u001f")
    var hash = -0x340d631b7bdddcdbL // 64-bit FNV offset basis in signed representation
    value.encodeToByteArray().forEach { byte ->
        hash = hash xor (byte.toLong() and 0xffL)
        hash *= 0x100000001b3L
    }

    val positive = hash and Long.MAX_VALUE
    return when (positive) {
        0L -> -1L
        else -> -positive
    }
}
