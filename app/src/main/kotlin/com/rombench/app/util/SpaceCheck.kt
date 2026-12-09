package com.rombench.app.util

import android.content.Context
import android.os.StatFs
import com.rombench.core.inspector.RomInspector

sealed interface SpaceCheckResult {
    data class Ok(val availableBytes: Long, val neededBytes: Long) : SpaceCheckResult
    data class Low(val availableBytes: Long, val neededBytes: Long) : SpaceCheckResult {
        fun warningMessage(): String =
            "Low storage: ${RomInspector.formatBytes(availableBytes)} free, " +
                "recommended at least ${RomInspector.formatBytes(neededBytes)} for safe conversion."
    }
    data object Unknown : SpaceCheckResult
}

object SpaceCheck {
    const val STANDARD_HEADROOM_MULTIPLIER = 2.5
    const val NCSD_HEADROOM_MULTIPLIER = 4.0

    fun checkCacheSpace(
        context: Context,
        inputSizeBytes: Long,
        headroomMultiplier: Double = STANDARD_HEADROOM_MULTIPLIER
    ): SpaceCheckResult {
        if (inputSizeBytes <= 0L) return SpaceCheckResult.Unknown
        val needed = (inputSizeBytes * headroomMultiplier).toLong()
        val avail = runCatching { StatFs(context.cacheDir.path).availableBytes }.getOrNull()
            ?: return SpaceCheckResult.Unknown

        return if (avail < needed) SpaceCheckResult.Low(avail, needed)
        else SpaceCheckResult.Ok(avail, needed)
    }
}
