package org.firstinspires.ftc.teamcode

import com.acmerobotics.dashboard.config.Config
import com.pedropathing.math.Pose
import com.pedropathing.drivetrain.DrivePowers
import com.pedropathing.follower.Follower
import com.pedropathing.algorithm.Foresight
import com.pedropathing.revhub.drivetrains.Mecanum
import com.pedropathing.revhub.localizers.PinpointLocalizer
import com.qualcomm.robotcore.eventloop.opmode.LinearOpMode
import com.qualcomm.robotcore.util.RobotLog
import org.firstinspires.ftc.teamcode.pedro.Constants
import kotlin.math.abs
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

/** In-memory, single-use handoff. New autonomous clears it; no time limit. */
internal object MatchPose {
    data class Snapshot(val pose: Pose, val autoName: String)
    private var latest: Snapshot? = null

    @Synchronized fun clear() { latest = null }

    @Synchronized fun save(pose: Pose, autoName: String) {
        if (!PoseFeedback.valid(pose)) {
            latest = null
            return
        }
        // Copy the measurements; do not retain a possibly mutable library object.
        latest = Snapshot(Pose(pose.x(), pose.y(), pose.heading()), autoName)
    }

    @Synchronized fun takeRecent(): Snapshot? {
        val saved = latest
        latest = null // A handoff can be consumed only once.
        return saved // Keep the last valid pose regardless of transition delay.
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
    // Reuse the V6 TeleOp adapter: Pedro sees the exact sample we validated.
    private val localizer = follower.localizer as SampledLocalizer
    private var lastGood: Pose? = null
    private var lastGoodTime = 0L
    private var faultCount = 0
    private var lastFault = "None"

    fun showInit() {
        sample()
        telemetry.addData("Pinpoint", sensor.deviceStatus)
        PoseFeedback.show(telemetry, follower.pose(), true)
    }

    private fun sample(): GoBildaPinpointDriver.DeviceStatus {
        try {
            localizer.sample()
            return sensor.deviceStatus
        } catch (e: RuntimeException) {
            throw LocalizationFault("Pinpoint read exception: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun checkReady(status: GoBildaPinpointDriver.DeviceStatus) {
        if (status != GoBildaPinpointDriver.DeviceStatus.READY)
            throw LocalizationFault("Pinpoint not READY: $status")
        val v = localizer.velocity()
        if (!PoseFeedback.valid(follower.pose()) || !v.vx.isFinite() ||
            !v.vy.isFinite() || !v.omega.isFinite())
            throw LocalizationFault("Invalid Pinpoint pose/velocity")
    }

    fun begin(start: Pose) {
        // Start anchoring stays strict; never guess a field origin.
        checkReady(sample())
        follower.setPose(start)
        update()
    }

    private fun acceptSample() {
        val pose = follower.pose()
        lastGood = Pose(pose.x(), pose.y(), pose.heading())
        lastGoodTime = System.nanoTime()
        // Same Pedro follower, algorithm, drivetrain and scheduler as before.
        // Its Localizer.update() is a no-op because sample() already ran.
        follower.update()
        MatchPose.save(pose, name)
        telemetry.addData("Pinpoint", sensor.deviceStatus)
        telemetry.addData("Auto recovered faults", faultCount)
        telemetry.addData("Last auto fault", lastFault)
        PoseFeedback.show(telemetry, pose, true)
    }

    // Keep shooting/startup strict: no waiting with the feeder running.
    fun update() {
        checkReady(sample())
        acceptSample()
    }

    // Only the driving phase is eligible for bounded bad-read recovery.
    // No follower/scheduler update or drive command uses the rejected sample.
    fun updateDriving(op: LinearOpMode) {
        var status = sample()
        if (status == GoBildaPinpointDriver.DeviceStatus.READY) {
            checkReady(status)
            acceptSample()
            return
        }
        follower.drivetrain.stop(true)
        MatchPose.clear()
        if (status.name != "FAULT_BAD_READ") checkReady(status)
        val previous = lastGood ?: throw LocalizationFault("Bad read without a valid prior pose")
        val deadline = lastGoodTime + 250_000_000L
        faultCount++
        lastFault = status.name
        RobotLog.ww("BioBuzzAuto", "$name: $lastFault; pausing drive (fault $faultCount)")
        telemetry.addData("Pinpoint", "FAULT_BAD_READ: paused; retrying")
        telemetry.update()
        while (status.name == "FAULT_BAD_READ" && op.opModeIsActive() && System.nanoTime() < deadline) {
            op.sleep(10)
            if (!op.opModeIsActive() || System.nanoTime() >= deadline) break
            status = sample()
        }
        if (!op.opModeIsActive()) throw LocalizationFault("Stopped during Pinpoint recovery")
        if (System.nanoTime() >= deadline) throw LocalizationFault("Pinpoint bad read: recovery exceeded 250 ms")
        checkReady(status)
        val pose = follower.pose()
        val dt = (System.nanoTime() - lastGoodTime) / 1e9
        // Match the existing V6 TeleOp continuity limits for a recovered sample.
        if (hypot(pose.x()-previous.x(), pose.y()-previous.y()) > 3.0 + 120.0*dt ||
            abs(PoseFeedback.angleError(pose.heading(), previous.heading())) > 0.35 + 12.0*dt)
            throw LocalizationFault("Pinpoint pose discontinuity after bad read")
        RobotLog.ii("BioBuzzAuto", "$name: recovered from $lastFault; continuing existing path")
        // Do not call follower.stop() on recovery: it would discard the path.
        // Continue the existing follower only after the sample passes validation.
        acceptSample()
    }

    companion object {
        // Same construction as Constants.create(), with the existing V6 sampling adapter.
        // No edits to Constants, Pedro algorithms or path coordinates.
        fun createFollower(hardwareMap: HardwareMap): Follower = Follower(
            SampledLocalizer(PinpointLocalizer(hardwareMap, Constants.localizerConfig)),
            Mecanum(hardwareMap, Constants.drivetrainConfig),
            Foresight(Constants.foresightConfig)
        )

        // Called only after drive and shooter are stopped. Keep the reason visible
        // until the official OpMode stop instead of returning immediately.
        fun reportStopped(op: LinearOpMode, name: String, error: LocalizationFault) {
            val reason = error.message ?: "Localization fault"
            RobotLog.ee("BioBuzzAuto", "$name: STOPPED: $reason")
            do {
                op.telemetry.addData("STOPPED", reason)
                op.telemetry.update()
                if (!op.opModeIsActive()) break
                op.sleep(100)
            } while (op.opModeIsActive())
        }

        fun stop(follower: Follower) {
            // Do not call update() to stop: that would require a working localizer.
            follower.stop()
            follower.drivetrain.drive(DrivePowers(0.0, 0.0, 0.0), true)
        }
    }
}
