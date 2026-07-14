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

import com.shub39.grit.core.tasks.Task
import kotlinx.datetime.LocalDateTime

/** Minimal contract exposed by Trail Runner Coach to Grit. */
data class TrailRunnerPlanTask(
    val workoutId: String,
    val title: String,
    val plannedStart: LocalDateTime?,
    val completed: Boolean? = null,
    /** True only when Coach intentionally changes the user's current schedule. */
    val coachOverridesUserSchedule: Boolean = false,
)

/** Task-first adapter: Trail Runner Coach supplies tasks; Grit remains the interaction owner. */
class TrailRunnerTaskAdapter(private val bridge: ExternalTaskBridge) {
    suspend fun syncPlan(
        plan: List<TrailRunnerPlanTask>,
        pruneCancelledWorkouts: Boolean = false,
    ): List<ExternalTaskImportResult> =
        bridge.syncSnapshot(
            drafts =
                plan.map { item ->
                    ExternalTaskDraft(
                        source = SOURCE,
                        externalId = item.workoutId,
                        title = item.title,
                        reminder = item.plannedStart,
                        completed = item.completed,
                        categoryName = CATEGORY,
                        overwriteUserFields = item.coachOverridesUserSchedule,
                    )
                },
            source = SOURCE,
            categoryName = CATEGORY,
            pruneMissing = pruneCancelledWorkouts,
        )

    suspend fun markWorkoutCompleted(workoutId: String, completed: Boolean = true): Task? =
        bridge.setCompleted(SOURCE, workoutId, completed)

    suspend fun rescheduleWorkout(workoutId: String, plannedStart: LocalDateTime?): Task? =
        bridge.reschedule(SOURCE, workoutId, plannedStart)

    suspend fun removeWorkout(workoutId: String): Boolean = bridge.delete(SOURCE, workoutId)

    fun gritTaskId(workoutId: String): Long = bridge.taskId(SOURCE, workoutId)

    companion object {
        const val SOURCE = "trail-runner-coach"
        const val CATEGORY = "Training"
    }
}
