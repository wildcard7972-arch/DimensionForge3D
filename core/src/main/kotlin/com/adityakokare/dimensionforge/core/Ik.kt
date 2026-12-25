package com.adityakokare.dimensionforge.core

import kotlin.math.*

object Ik {
    private fun worldOf(info: ModelInfo, rot: Map<String, Quat>, bone: String): Pair<Vec3, Quat> {
        val j = info.joints.getValue(bone)
        val local = rot[bone] ?: Quat()
        val p = j.parent ?: return j.translation to local
        val (pp, pq) = worldOf(info, rot, p)
        return (pp + pq.rotate(j.translation)) to (pq * local)
    }

    fun position(info: ModelInfo, rot: Map<String, Quat>, bone: String) = worldOf(info, rot, bone).first

    /**
     * Analytic two-bone IK in model space. [end] is the hand or foot; its parent and
     * grandparent are rotated. Assumes joint nodes carry no rest rotation (true for the
     * built-in rig; imported rigs with rest rotations will be approximate).
     */
    fun solve(info: ModelInfo, rot: MutableMap<String, Quat>, end: String, target: Vec3, pole: Vec3) {
        val mid = info.joints[end]?.parent ?: return
        val top = info.joints[mid]?.parent ?: return
        val (a, aq) = worldOf(info, rot, top)
        val (b, bq) = worldOf(info, rot, mid)
        val c = position(info, rot, end)
        val lab = (b - a).length(); val lcb = (b - c).length()
        if (lab < 1e-6 || lcb < 1e-6) return
        val lat = (target - a).length().coerceIn(1e-4, lab + lcb - 1e-4)
        fun angle(u: Vec3, v: Vec3) = acos(u.normalized().dot(v.normalized()).coerceIn(-1.0, 1.0))
        fun law(x: Double) = acos(x.coerceIn(-1.0, 1.0))
        val acab0 = angle(c - a, b - a)
        val babc0 = angle(a - b, c - b)
        val acat0 = angle(c - a, target - a)
        val acab1 = law((lcb * lcb - lab * lab - lat * lat) / (-2 * lab * lat))
        val babc1 = law((lat * lat - lab * lab - lcb * lcb) / (-2 * lab * lcb))
        var axis0 = (c - a).cross(b - a)
        if (axis0.length() < 1e-5) axis0 = (c - a).cross(pole)
        if (axis0.length() < 1e-5) axis0 = (c - a).cross(Vec3(0.0, 1.0, 0.0))
        axis0 = axis0.normalized()
        val axis1 = (c - a).cross(target - a)
        val r0 = Quat.axisAngle(aq.inverse().rotate(axis0), acab1 - acab0)
        val r1 = Quat.axisAngle(bq.inverse().rotate(axis0), babc1 - babc0)
        val r2 = if (axis1.length() < 1e-9) Quat() else Quat.axisAngle(aq.inverse().rotate(axis1), acat0)
        rot[top] = ((rot[top] ?: Quat()) * r2 * r0).normalized()
        rot[mid] = ((rot[mid] ?: Quat()) * r1).normalized()
    }
}
