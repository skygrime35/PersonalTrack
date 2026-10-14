package com.personaltrack.map

/**
 * Douglas-Peucker on a polyline in a metric plane, bounded by a tolerance: the vertices it drops all
 * lie within the tolerance of the simplified segment that replaces them, so the simplified line and the
 * original are within the tolerance of each other everywhere (each original edge has both ends within
 * the tolerance of one convex segment, and each simplified segment is covered by the original stretch
 * whose projection runs from one end of it to the other). Distances are to the segment, not to its
 * supporting line, so a hairpin whose return leg runs past the chord's ends still counts.
 *
 * Iterative (an explicit span stack, no recursion: a 50k-vertex line must not depend on the thread's
 * stack depth). The line is cut into independent spans at every [forced] vertex and every [CHUNK]
 * vertices, so the worst case (a spiral, where each split peels one vertex) is O(n * CHUNK), linear in
 * n, and the usual case O(n log CHUNK). Each chunk cut keeps one extra vertex: under 0.1 % of the line.
 */
internal object LineSimplifier {
    const val CHUNK = 1024

    /**
     * Which vertices of the polyline ([x], [y], metres) to keep at [toleranceMeters]: always the
     * first, the last and every [forced] one.
     */
    fun keep(
        x: DoubleArray,
        y: DoubleArray,
        toleranceMeters: Double,
        forced: BooleanArray? = null,
    ): BooleanArray {
        val n = x.size
        val keep = BooleanArray(n)
        if (n == 0) return keep
        keep[0] = true
        keep[n - 1] = true
        val stack = IntArray(2 * (CHUNK + 1))
        val toleranceSq = toleranceMeters * toleranceMeters
        var anchor = 0
        for (i in 1 until n) {
            if (i == n - 1 || forced?.get(i) == true || i - anchor >= CHUNK) {
                keep[i] = true
                simplifySpan(x, y, anchor, i, toleranceSq, keep, stack)
                anchor = i
            }
        }
        return keep
    }

    /** Douglas-Peucker between the kept vertices [from] and [to], at most [CHUNK] apart. */
    private fun simplifySpan(
        x: DoubleArray,
        y: DoubleArray,
        from: Int,
        to: Int,
        toleranceSq: Double,
        keep: BooleanArray,
        stack: IntArray,
    ) {
        var top = 0
        stack[top++] = from
        stack[top++] = to
        while (top > 0) {
            val b = stack[--top]
            val a = stack[--top]
            var worst = -1
            var worstSq = toleranceSq
            for (k in a + 1 until b) {
                val d = distanceToSegmentSq(x[k], y[k], x[a], y[a], x[b], y[b])
                if (d > worstSq) {
                    worstSq = d
                    worst = k
                }
            }
            if (worst < 0) continue
            keep[worst] = true
            stack[top++] = a
            stack[top++] = worst
            stack[top++] = worst
            stack[top++] = b
        }
    }

    /** Squared distance from (px, py) to the segment (ax, ay)-(bx, by). */
    fun distanceToSegmentSq(
        px: Double,
        py: Double,
        ax: Double,
        ay: Double,
        bx: Double,
        by: Double,
    ): Double {
        val dx = bx - ax
        val dy = by - ay
        val lengthSq = dx * dx + dy * dy
        val t = if (lengthSq == 0.0) 0.0 else (((px - ax) * dx + (py - ay) * dy) / lengthSq).coerceIn(0.0, 1.0)
        val ex = px - (ax + t * dx)
        val ey = py - (ay + t * dy)
        return ex * ex + ey * ey
    }
}
