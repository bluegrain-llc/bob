package com.bluegrain.garageaid

import kotlinx.coroutines.Job

/** Main-thread handoff: cancelled work retains ownership until its cleanup completes. */
internal class ObdMonitorRunQueue<T> {
    var work: Job? = null
        private set
    private var pending: T? = null

    fun defer(request: T): Boolean {
        val current = work ?: return false
        if (!current.isActive) pending = request
        return true
    }

    fun install(job: Job) { check(work == null); work = job }
    fun clearPending() { pending = null }

    fun complete(job: Job): T? {
        check(work === job && job.isCompleted)
        work = null
        return pending.also { pending = null }
    }
}
