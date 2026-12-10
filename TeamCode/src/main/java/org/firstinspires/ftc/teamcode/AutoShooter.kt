package org.firstinspires.ftc.teamcode

import com.qualcomm.robotcore.eventloop.opmode.LinearOpMode
import com.qualcomm.robotcore.hardware.CRServo
import com.qualcomm.robotcore.hardware.DcMotor
import com.qualcomm.robotcore.hardware.DcMotorEx
import com.qualcomm.robotcore.hardware.DcMotorSimple
import com.qualcomm.robotcore.hardware.PIDFCoefficients
import com.qualcomm.robotcore.util.ElapsedTime
import org.firstinspires.ftc.robotcore.external.hardware.camera.WebcamName
import org.firstinspires.ftc.vision.VisionPortal
import org.firstinspires.ftc.vision.apriltag.AprilTagProcessor
import kotlin.math.abs

/** Snapshot Dashboard values at INIT, so editing a number mid-match cannot change a shot. */
internal data class AutoShotSettings(
    val velocity: Double,
    val spinUpSeconds: Double,
    val feedSeconds: Double,
    val power: Double,
    val requiredTags: Int,
    val speedTolerance: Double,
    val pauseOnSpeedDrop: Boolean,
    val p: Double, val i: Double, val d: Double, val f: Double
) {
    fun valid(): Boolean = velocity.isFinite() && velocity > 0 &&
        spinUpSeconds in 0.0..20.0 && feedSeconds in 0.1..20.0 &&
        spinUpSeconds + feedSeconds <= 20.0 && power in -1.0..1.0 && power != 0.0 &&
        requiredTags >= 0 && speedTolerance.isFinite() && speedTolerance >= 0 &&
        speedTolerance < velocity && listOf(p, i, d, f).all { it.isFinite() && it >= 0 }

    companion object {
        fun fromDashboard(
            velocity: Double,
            spinUp: Double,
            feed: Double,
            requiredTags: Int = DownTuning.REQUIRED_TAG_COUNT
        ) = AutoShotSettings(
            velocity, spinUp, feed,
            DownTuning.WINDMILL_POWER,
            requiredTags,
            DownTuning.VELOCITY_TOLERANCE,
            DownTuning.PAUSE_FEED_ON_SPEED_DROP,
            DownTuning.LAUNCHER_P,
            DownTuning.LAUNCHER_I,
            DownTuning.LAUNCHER_D,
            DownTuning.LAUNCHER_F
        )
    }
}

/** Same launcher, servo, and camera setup the team used in Down. Never commands drive motors. */
internal class AutoShooter(private val op: LinearOpMode, private val settings: AutoShotSettings) {
    private var launcher: DcMotorEx? = null
    private var windmill: CRServo? = null
    private var portal: VisionPortal? = null
    private var tags: AprilTagProcessor? = null
    private var ready = false
    private var failure = "Shooter not prepared"

    fun prepare() {
        if (!settings.valid()) {
            failure = "Invalid shooter settings; path only"
            op.telemetry.addData("Shooter", failure)
            return
        }
        try {
            launcher = op.hardwareMap.get(DcMotorEx::class.java, "launcher")
            launcher!!.power = 0.0
            windmill = op.hardwareMap.get(CRServo::class.java, "windmillServo")
            windmill!!.power = 0.0
            windmill!!.direction = DcMotorSimple.Direction.FORWARD
            launcher!!.mode = DcMotor.RunMode.RUN_USING_ENCODER
            launcher!!.setPIDFCoefficients(DcMotor.RunMode.RUN_USING_ENCODER,
                PIDFCoefficients(settings.p, settings.i, settings.d, settings.f))
            val processor = AprilTagProcessor.Builder().build()
            tags = processor
            portal = VisionPortal.Builder()
                .setCamera(op.hardwareMap.get(WebcamName::class.java, "Webcam 1"))
                .addProcessor(processor).build()
            ready = true
            op.telemetry.addData("Shooter", "Ready; camera initializing")
            op.telemetry.addData("Launcher target", settings.velocity)
        } catch (e: RuntimeException) {
            failure = "Shooter init failed: ${e.message ?: e.javaClass.simpleName}"
            op.telemetry.addData("Shooter", failure)
            close()
        }
    }

    private fun visibleTags(): Int = try {
        if (portal?.cameraState == VisionPortal.CameraState.STREAMING)
            tags?.detections?.map { it.id }?.distinct()?.size ?: 0 else 0
    } catch (_: RuntimeException) {
        // A lost camera is not permission to feed artifacts.
        0
    }

    private fun atSpeed(actual: Double): Boolean = actual.isFinite() &&
        abs(actual - settings.velocity) <= settings.speedTolerance

    /** Preserve the original timed spin-up and feed windows; skip feeding when not ready. */
    fun shoot(updatePose: () -> Unit): String {
        if (!ready) return failure
        val motor = launcher ?: return failure
        val feeder = windmill ?: return failure
        val timer = ElapsedTime()
        var lastValidTagTime = -100.0
        try {
            if (!op.opModeIsActive()) return "Stopped"
            motor.setVelocity(settings.velocity)
            timer.reset()
            while (op.opModeIsActive() && timer.seconds() < settings.spinUpSeconds) {
                updatePose()
                op.telemetry.addData("Status", "Spinning up")
                op.telemetry.addData("Seconds remaining", "%.1f", settings.spinUpSeconds - timer.seconds())
                val currentTags = visibleTags()
                if (currentTags >= settings.requiredTags) {
                    lastValidTagTime = timer.seconds()
                }
                op.telemetry.addData("Distinct tags", currentTags)
                op.telemetry.addData("Last valid tags (sec ago)",
                    timer.seconds() - lastValidTagTime)
                op.telemetry.addData("Launcher target", settings.velocity)
                op.telemetry.addData("Launcher actual", motor.velocity)
                op.telemetry.update()
                op.sleep(20)
            }
            if (!op.opModeIsActive()) return "Stopped"
            val count = visibleTags()
            if (count < settings.requiredTags &&
                timer.seconds() - lastValidTagTime > 2.0) {
                return "No shot: No recent valid tags"
            }
            if (!atSpeed(motor.velocity)) return "No shot: flywheel outside velocity tolerance"

            // Keep the original wall-clock feed window. Optional recovery pauses must be tested.
            var fed = false
            timer.reset()
            while (op.opModeIsActive() && timer.seconds() < settings.feedSeconds) {
                updatePose()
                val actual = motor.velocity
                val canFeed = !settings.pauseOnSpeedDrop || atSpeed(actual)
                feeder.power = if (canFeed) settings.power else 0.0
                if (canFeed) fed = true
                op.telemetry.addData("Status", if (canFeed) "Feeding" else "Waiting for flywheel recovery")
                op.telemetry.addData("Tags at decision", "$count/${settings.requiredTags}")
                op.telemetry.addData("Launcher target", settings.velocity)
                op.telemetry.addData("Launcher actual", actual)
                op.telemetry.update()
                op.sleep(20)
            }
            return if (fed) "Feed window complete (score not measured)" else "No feed: velocity unstable"
        } finally {
            try { feeder.power = 0.0 } finally { motor.power = 0.0 }
        }
    }

    fun close() {
        ready = false
        try { windmill?.power = 0.0 } catch (_: RuntimeException) { }
        try { launcher?.power = 0.0 } catch (_: RuntimeException) { }
        try { portal?.close() } catch (_: RuntimeException) { }
        portal = null
    }
}
