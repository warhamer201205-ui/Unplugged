package com.h_ide4pda.unplugged

/** One line of the process list of "System processes". */
data class ProcRow(val uid: Int, val name: String, val cpuMs: Long, val mah: Double?)

object SystemProcs {
    const val TOP = 15

    /** CPU drain of the UID shared by the CPU time of its processes; null without a CPU figure. */
    fun share(uidCpuMah: Double?, procMs: Long, uidProcsMs: Long): Double? =
        if (uidCpuMah == null || uidProcsMs <= 0) null else uidCpuMah * procMs / uidProcsMs

    fun top(stats: Stats, count: Int = TOP): List<ProcRow> {
        val sums = stats.procs.groupBy { it.uid }.mapValues { (_, list) -> list.sumOf { it.cpuMs } }
        return stats.procs.filter { it.cpuMs > 0 }.sortedByDescending { it.cpuMs }.take(count).map {
            ProcRow(it.uid, it.name, it.cpuMs, share(stats.systemCpu[it.uid], it.cpuMs, sums[it.uid] ?: 0L))
        }
    }
}
