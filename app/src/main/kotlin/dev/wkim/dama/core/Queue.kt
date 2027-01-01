package dev.wkim.dama.core

/**
 * 차례로 받을 목록. 화면과 서비스가 다른 스레드에서 쓰므로 모두 잠그고 다룬다.
 * [F]는 실패 안내, [R]은 저장 결과.
 */
class Queue<F : Any, R : Any> {
    data class View<F, R>(
        val current: Job?, val waiting: List<Job>, val saved: Int, val failed: List<Pair<Job, F>>,
        val stopped: F?, val last: R?,
    ) {
        /** 지금까지와 앞으로를 모두 더한 수. */
        val total get() = saved + failed.size + waiting.size + if (current != null) 1 else 0
        val position get() = saved + failed.size + 1
        val idle get() = current == null && waiting.isEmpty()
    }

    private val waiting = ArrayDeque<Job>()
    private val failed = mutableListOf<Pair<Job, F>>()
    private var current: Job? = null
    private var saved = 0
    private var stopped: F? = null
    private var last: R? = null

    @Synchronized fun view() = View(current, waiting.toList(), saved, failed.toList(), stopped, last)

    /** 쉬고 있었으면 지난 결과를 비우고 시작한다. 멈춰 있었으면 남은 것부터 이어진다. */
    @Synchronized fun add(jobs: List<Job>) {
        if (current == null && waiting.isEmpty()) clear()
        stopped = null
        waiting += jobs
    }

    /** 앱이 꺼지기 전에 남은 것을 멈춘 상태로 되살린다. */
    @Synchronized fun restore(jobs: List<Job>, reason: F) {
        if (jobs.isEmpty() || current != null || waiting.isNotEmpty()) return
        waiting += jobs
        stopped = reason
    }

    @Synchronized fun peek(): Job? = if (stopped == null) waiting.firstOrNull() else null

    @Synchronized fun next(): Job? {
        current = if (stopped == null) waiting.removeFirstOrNull() else null
        return current
    }

    @Synchronized fun save(result: R) {
        if (current == null) return
        saved++
        last = result
        current = null
    }

    @Synchronized fun fail(reason: F) {
        current?.let { failed += it to reason }
        current = null
    }

    /** 계속해도 소용없는 문제다. 받던 것을 맨 앞에 되돌리고 멈춘다. */
    @Synchronized fun stop(reason: F) {
        current?.let { waiting.addFirst(it.also { job -> job.video = null }) }
        current = null
        stopped = reason
    }

    @Synchronized fun resume() { stopped = null }

    @Synchronized fun retryFailed() {
        waiting += failed.map { it.first }
        failed.clear()
        stopped = null
    }

    @Synchronized fun cancelCurrent() { current = null }

    @Synchronized fun cancelAll() {
        waiting.clear()
        current = null
        stopped = null
    }

    @Synchronized fun clear() {
        cancelAll()
        failed.clear()
        saved = 0
        last = null
    }
}
