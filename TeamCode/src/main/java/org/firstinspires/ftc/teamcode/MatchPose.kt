package org.firstinspires.ftc.teamcode

import com.acmerobotics.dashboard.config.Config
import com.pedropathing.math.Pose
import com.pedropathing.drivetrain.DrivePowers
import com.pedropathing.follower.Follower
import com.qualcomm.hardware.gobilda.GoBildaPinpointDriver
import com.qualcomm.robotcore.hardware.HardwareMap
import org.firstinspires.ftc.robotcore.external.Telemetry
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** Approximate CELL aim references in Pedro Visualizer coordinates, inches.
 * Verify on the field; these are NOT certified opening positions or active-cell detection.
 */
@Config
object GoalTuning {
    @JvmField var ENABLE_GOAL_TELEMETRY = true
    @JvmField var RED_UPPER_X = 58.50
    @JvmField var RED_UPPER_Y = 79.964
    @JvmField var RED_LOWER_X = 58.50
    @JvmField var RED_LOWER_Y = 61.436
    @JvmField var BLUE_UPPER_X = 84.00
    @JvmField var BLUE_UPPER_Y = 79.964
    @JvmField var BLUE_LOWER_X = 84.00
    @JvmField var BLUE_LOWER_Y = 61.436
    // 0 = all four, 1 = red upper, 2 = red lower, 3 = blue upper, 4 = blue lower.
    // Display filter ONLY. Never controls shooting or movement.
    @JvmField var DISPLAY_TARGET = 0
    // Direction the launcher points relative to Pedro's forward heading.
    @JvmField var LAUNCHER_OFFSET_DEGREES = 0.0
    // Optional measured target; replaces the four estimates in telemetry only.
    @JvmField var USE_CUSTOM_TARGET = false
    @JvmField var GOAL_X_INCHES = 0.0
    @JvmField var GOAL_Y_INCHES = 0.0
}

/** In-memory only. Never use a previous match's saved coordinates to control the robot. */
internal object MatchPose {
    data class Snapshot(val pose: Pose, val autoName: String, val savedAtNanos: Long)
    private var latest: Snapshot? = null

    @Synchronized fun clear() { latest = null }

    @Synchronized fun save(pose: Pose, autoName: String) {
        if (!PoseFeedback.valid(pose)) {
            latest = null
            return
        }
        // Copy the measurements; do not retain a possibly mutable library object.
        latest = Snapshot(Pose(pose.x(), pose.y(), pose.heading()), autoName, System.nanoTime())
    }

    @Synchronized fun takeRecent(): Snapshot? {
        val saved = latest
        latest = null // A handoff can be consumed only once.
        return saved?.takeIf { System.nanoTime() - it.savedAtNanos in 0L..30_000_000_000L }
    }
}

internal object PoseFeedback {
    fun valid(p: Pose): Boolean = p.x().isFinite() && p.y().isFinite() && p.heading().isFinite()
    fun angleError(target: Double, current: Double): Double =
        atan2(sin(target - current), cos(target - current))

    fun show(telemetry: Telemetry, p: Pose, fieldPose: Boolean) {
        telemetry.addData("X (in)", "%.1f", p.x())
        telemetry.addData("Y (in)", "%.1f", p.y())
        telemetry.addData("Heading (deg)", "%.1f", Math.toDegrees(p.heading()))
        if (!GoalTuning.ENABLE_GOAL_TELEMETRY) return
        if (!fieldPose || !valid(p)) {
            telemetry.addData("Goal estimate", "Unavailable: field origin unknown")
            return
        }
        val offset = Math.toRadians(GoalTuning.LAUNCHER_OFFSET_DEGREES)
        if (!offset.isFinite()) return
        val targets = if (GoalTuning.USE_CUSTOM_TARGET) listOf(
            Triple("Custom", GoalTuning.GOAL_X_INCHES, GoalTuning.GOAL_Y_INCHES)
        ) else listOf(
            Triple("Red upper", GoalTuning.RED_UPPER_X, GoalTuning.RED_UPPER_Y),
            Triple("Red lower", GoalTuning.RED_LOWER_X, GoalTuning.RED_LOWER_Y),
            Triple("Blue upper", GoalTuning.BLUE_UPPER_X, GoalTuning.BLUE_UPPER_Y),
            Triple("Blue lower", GoalTuning.BLUE_LOWER_X, GoalTuning.BLUE_LOWER_Y)
        )
        telemetry.addData("Goal estimates", "Planar center range; verify raised CELL; +CCW")
        targets.forEachIndexed { index, (label, x, y) ->
            if (!GoalTuning.USE_CUSTOM_TARGET && GoalTuning.DISPLAY_TARGET in 1..4 &&
                GoalTuning.DISPLAY_TARGET != index + 1) return@forEachIndexed
            val aim = goalEstimate(p, x, y, offset) ?: return@forEachIndexed
            telemetry.addData("$label (in / aim deg)", "%.1f / %+.1f", aim.first, Math.toDegrees(aim.second))
        }
    }

    // Horizontal distance from robot center and shortest rotation needed to face target.
    fun goalEstimate(p: Pose, x: Double, y: Double, offset: Double): Pair<Double, Double>? {
        if (!valid(p) || !x.isFinite() || !y.isFinite() || !offset.isFinite()) return null
        val dx = x - p.x()
        val dy = y - p.y()
        val distance = hypot(dx, dy)
        if (!distance.isFinite() || distance <= 0.01) return null
        return distance to angleError(atan2(dy, dx) - offset, p.heading())
    }

    fun showReference(telemetry: Telemetry, p: Pose, ref: Pose) {
        telemetry.addData("Shot reference distance (in)", "%.1f", hypot(ref.x()-p.x(), ref.y()-p.y()))
        telemetry.addData("Shot reference heading error (deg, +CCW)", "%.1f",
            Math.toDegrees(angleError(ref.heading(), p.heading())))
    }
}

/** Check the real sensor status, not merely whether its position contains numbers. */
internal class LocalizationFault(message: String) : RuntimeException(message)

internal class AutoPoseTracker(
    private val follower: Follower,
    hardwareMap: HardwareMap,
    private val telemetry: Telemetry,
    private val name: String
) {
    private val sensor = hardwareMap.get(GoBildaPinpointDriver::class.java, "odomitry")

    fun showInit() {
        telemetry.addData("Pinpoint", sensor.deviceStatus)
        PoseFeedback.show(telemetry, follower.pose(), true)
    }

    private fun checkReady() {
        val status = sensor.deviceStatus
        if (status != GoBildaPinpointDriver.DeviceStatus.READY)
            throw LocalizationFault("Pinpoint not READY: $status")
        if (!PoseFeedback.valid(follower.pose())) throw LocalizationFault("Invalid Pinpoint pose")
    }

    fun begin(start: Pose) {
        // Refresh before trusting a stored status, while the follower is still idle.
        follower.update()
        checkReady()
        follower.setPose(start)
        update()
    }

    fun update() {
        checkReady()
        follower.update()
        checkReady()
        val pose = follower.pose()
        MatchPose.save(pose, name)
        telemetry.addData("Pinpoint", sensor.deviceStatus)
        PoseFeedback.show(telemetry, pose, true)
    }

    companion object {
        fun stop(follower: Follower) {
            // Do not call update() to stop: that would require a working localizer.
            follower.stop()
            follower.drivetrain.drive(DrivePowers(0.0, 0.0, 0.0), true)
        }
    }
}
