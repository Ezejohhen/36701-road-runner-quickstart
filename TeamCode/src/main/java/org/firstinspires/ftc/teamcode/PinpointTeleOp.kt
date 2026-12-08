package org.firstinspires.ftc.teamcode

import com.acmerobotics.dashboard.FtcDashboard
import com.acmerobotics.dashboard.config.Config
import com.acmerobotics.dashboard.telemetry.MultipleTelemetry
import com.pedropathing.math.Pose
import com.pedropathing.revhub.localizers.PinpointLocalizer
import com.qualcomm.hardware.gobilda.GoBildaPinpointDriver
import com.qualcomm.robotcore.eventloop.opmode.OpMode
import com.qualcomm.robotcore.eventloop.opmode.TeleOp
import com.qualcomm.robotcore.hardware.CRServo
import com.qualcomm.robotcore.hardware.DcMotor
import com.qualcomm.robotcore.hardware.DcMotorEx
import com.qualcomm.robotcore.hardware.DcMotorSimple
import com.qualcomm.robotcore.hardware.PIDFCoefficients
import org.firstinspires.ftc.teamcode.pedro.Constants
import kotlin.math.abs
import kotlin.math.hypot

// Field presets are opt-in and tied to the autonomous origin used during calibration.
// Copy verified coordinates and speeds into these defaults before competition.
@Config
object ShotPresetTuning {
    @JvmField var A_ENABLED = false
    @JvmField var A_X = 0.0
    @JvmField var A_Y = 0.0
    @JvmField var A_HEADING_DEG = 0.0
    @JvmField var A_VELOCITY = 1250.0
    @JvmField var A_AUTO = 0 // 1 = Down, 2 = UP
    @JvmField var X_ENABLED = false
    @JvmField var X_X = 0.0
    @JvmField var X_Y = 0.0
    @JvmField var X_HEADING_DEG = 0.0
    @JvmField var X_VELOCITY = 1250.0
    @JvmField var X_AUTO = 0
    @JvmField var B_ENABLED = false
    @JvmField var B_X = 0.0
    @JvmField var B_Y = 0.0
    @JvmField var B_HEADING_DEG = 0.0
    @JvmField var B_VELOCITY = 1250.0
    @JvmField var B_AUTO = 0
}

internal data class ShotPreset(val pose: Pose, val velocity: Double)

// A release before two seconds selects only; a long press saves once, if stationary.
internal class PresetPress {
    private var since: Long? = null
    private var anchor: Pose? = null
    private var eligible = false
    private var finished = false
    // 0 = no action, 1 = select, 2 = save, 3 = rejected long press.
    fun update(pressed: Boolean, now: Long, pose: Pose?, stationary: Boolean): Int {
        if (!pressed) {
            val select = since != null && !finished
            val short = since?.let { now - it < 2_000_000_000L } ?: false
            since = null; anchor = null; eligible = false; finished = false
            return if (select) { if (short) 1 else 3 } else 0
        }
        if (since == null) {
            since = now
            anchor = pose?.let { Pose(it.x(), it.y(), it.heading()) }
            eligible = stationary && anchor != null
        }
        val first = anchor
        if (!stationary || pose == null || first == null ||
            hypot(pose.x()-first.x(), pose.y()-first.y()) > 0.5 ||
            abs(PoseFeedback.angleError(pose.heading(), first.heading())) > Math.toRadians(2.0)) eligible = false
        if (!finished && now - since!! >= 2_000_000_000L) {
            finished = true
            return if (eligible) 2 else 3
        }
        return 0
    }
}

@Config
object DriverTuning {
    @JvmField var LAUNCHER_VELOCITY = 1250.0
    @JvmField var SPEED_STEP = 25.0
    // Practice adjustment bounds, NOT motor ratings. Start with the team's existing speeds.
    @JvmField var MIN_TARGET = 1000.0
    @JvmField var MAX_TARGET = 1700.0
    // Optional reference-heading assist. Off until verified on the robot.
    @JvmField var ENABLE_REFERENCE_AIM = false
    // Set +1 if positive right-stick X increases Pedro heading; -1 if it decreases.
    // Zero deliberately prevents automatic turning until the sign has been tested.
    @JvmField var TURN_SIGN = 0
    // Practice only: one-shot known field start when running TeleOp without autonomous.
    // Place robot at the exact chosen pose; consumed at START. Never use to guess position.
    @JvmField var PRACTICE_START_AUTO = 0 // 0 = off, 1 = Down start, 2 = UP start
}

/** Separate OpMode: existing Mec BioBuzz StarterBot Teleop stays untouched as fallback. */
@TeleOp(name = "Mec BioBuzz Pinpoint", group = "StarterBot")
class PinpointTeleOp : OpMode() {
    private lateinit var lf: DcMotor
    private lateinit var rf: DcMotor
    private lateinit var lb: DcMotor
    private lateinit var rb: DcMotor
    private lateinit var intake: DcMotor
    private lateinit var launcher: DcMotorEx
    private lateinit var windmill: CRServo
    private lateinit var leftIntake: CRServo
    private lateinit var rightIntake: CRServo
    private var localizer: PinpointLocalizer? = null
    private var sensor: GoBildaPinpointDriver? = null
    private var localizationMessage = "Not initialized"
    private var originSet = false
    private var fieldEstimate = false
    private var originLabel = "Relative to TeleOp start"
    private val presets = arrayOfNulls<ShotPreset>(3)
    private val presses = Array(3) { PresetPress() }
    private val presetNames = arrayOf("A", "X", "B")
    private var selected = -1
    private var presetMessage = "Hold A/X/B 2s to save; tap to recall"
    private var autoOrigin = 0

    private fun clearPresets() {
        presets.fill(null)
        selected = -1
        autoOrigin = 0
        presetMessage = "Presets cleared: position origin lost"
    }

    private fun loadFieldPresets() {
        fun load(index: Int, enabled: Boolean, x: Double, y: Double, heading: Double, speed: Double, origin: Int) {
            if (enabled && autoOrigin != 0 && origin == autoOrigin &&
                x.isFinite() && y.isFinite() && heading.isFinite() && speed in minTarget..maxTarget) {
                presets[index] = ShotPreset(Pose(x, y, Math.toRadians(heading)), speed)
            }
        }
        with(ShotPresetTuning) {
            load(0, A_ENABLED, A_X, A_Y, A_HEADING_DEG, A_VELOCITY, A_AUTO)
            load(1, X_ENABLED, X_X, X_Y, X_HEADING_DEG, X_VELOCITY, X_AUTO)
            load(2, B_ENABLED, B_X, B_Y, B_HEADING_DEG, B_VELOCITY, B_AUTO)
        }
    }
    private var target = 1250.0
    private var minTarget = 1000.0
    private var maxTarget = 1700.0
    private var speedStep = 25.0
    private var aimEnabled = false
    private var turnSign = 0
    private var previousUp = false
    private var previousDown = false

    override fun init() {
        telemetry = MultipleTelemetry(telemetry, FtcDashboard.getInstance().telemetry)
        // Names, directions, brake mode and PIDF copied from MECHANUMTEST.kt, not Pedro's motors.
        lf = hardwareMap.get(DcMotor::class.java, "left_front_drive")
        rf = hardwareMap.get(DcMotor::class.java, "right_front_drive")
        lb = hardwareMap.get(DcMotor::class.java, "left_back_drive")
        rb = hardwareMap.get(DcMotor::class.java, "right_back_drive")
        intake = hardwareMap.get(DcMotor::class.java, "intake")
        launcher = hardwareMap.get(DcMotorEx::class.java, "launcher")
        windmill = hardwareMap.get(CRServo::class.java, "windmillServo")
        leftIntake = hardwareMap.get(CRServo::class.java, "left_intake_servo")
        rightIntake = hardwareMap.get(CRServo::class.java, "right_intake_servo")
        lf.direction = DcMotorSimple.Direction.FORWARD
        rf.direction = DcMotorSimple.Direction.REVERSE
        lb.direction = DcMotorSimple.Direction.FORWARD
        rb.direction = DcMotorSimple.Direction.REVERSE
        listOf(lf, rf, lb, rb, intake).forEach {
            it.zeroPowerBehavior = DcMotor.ZeroPowerBehavior.BRAKE
            it.power = 0.0
        }
        launcher.power = 0.0
        launcher.mode = DcMotor.RunMode.RUN_USING_ENCODER
        launcher.setPIDFCoefficients(DcMotor.RunMode.RUN_USING_ENCODER, PIDFCoefficients(40.0, 0.0, 0.0, 12.5))
        rightIntake.direction = DcMotorSimple.Direction.REVERSE
        windmill.direction = DcMotorSimple.Direction.REVERSE
        leftIntake.power = 0.0
        rightIntake.power = 0.0
        windmill.power = 0.0

        // Snapshot Dashboard settings at INIT. D-pad changes only this match's target.
        if (DriverTuning.MIN_TARGET.isFinite() && DriverTuning.MAX_TARGET.isFinite() &&
            DriverTuning.MIN_TARGET >= 100.0 && DriverTuning.MAX_TARGET >= DriverTuning.MIN_TARGET) {
            minTarget = DriverTuning.MIN_TARGET
            maxTarget = DriverTuning.MAX_TARGET
        }
        target = (DriverTuning.LAUNCHER_VELOCITY.takeIf { it.isFinite() } ?: 1250.0).coerceIn(minTarget, maxTarget)
        speedStep = DriverTuning.SPEED_STEP.takeIf { it.isFinite() && it > 0 } ?: 25.0
        aimEnabled = DriverTuning.ENABLE_REFERENCE_AIM
        turnSign = DriverTuning.TURN_SIGN
        try {
            // Only the LOCALIZER is created. Never create a second drivetrain or follower here.
            sensor = hardwareMap.get(GoBildaPinpointDriver::class.java, "odomitry")
            localizer = PinpointLocalizer(hardwareMap, Constants.localizerConfig)
            localizationMessage = "Keep still; setting up Pinpoint"
        } catch (e: RuntimeException) {
            localizationFailed(e)
        }
        telemetry.addData("Pinpoint", localizationMessage)
        telemetry.addData("Target (ticks/sec)", target)
        telemetry.update()
    }

    private fun localizationFailed(e: RuntimeException) {
        localizationMessage = "Unavailable: ${e.message ?: e.javaClass.simpleName}"
        localizer = null
        sensor = null
        clearPresets()
        fieldEstimate = false
    }

    override fun start() {
        val saved = MatchPose.takeRecent()
        val practiceStart = DriverTuning.PRACTICE_START_AUTO
        DriverTuning.PRACTICE_START_AUTO = 0 // must explicitly arm again for another test
        val practicePose = when (practiceStart) {
            1 -> Pose(61.4652, 131.2036, Math.toRadians(-90.0))
            2 -> Pose(57.0, 3.9605, Math.toRadians(UpTuning.START_HEADING_DEGREES))
            else -> null
        }?.takeIf { PoseFeedback.valid(it) }
        // Do not reuse a field origin if Pinpoint is not ready at the start of TeleOp.
        try {
            val loc = localizer ?: return
            loc.update()
            if (sensor?.deviceStatus == GoBildaPinpointDriver.DeviceStatus.READY) {
                loc.setPose(practicePose ?: saved?.pose ?: Pose.zero())
                loc.update()
                originSet = true
                fieldEstimate = practicePose != null || saved != null
                originLabel = if (practicePose != null) "Manual practice field start: verify placement" else if (saved != null) "Estimated field pose from ${saved.autoName}" else "Relative to TeleOp start"
                autoOrigin = if (practicePose != null) practiceStart else when (saved?.autoName) { "Down" -> 1; "UP" -> 2; else -> 0 }
                loadFieldPresets()
            }
        } catch (e: RuntimeException) {
            localizationFailed(e)
        }
    }

    private fun readPose(): Pose? {
        val loc = localizer ?: return null
        return try {
            loc.update()
            val status = sensor?.deviceStatus
            localizationMessage = status?.toString() ?: "Unknown status"
            if (status != GoBildaPinpointDriver.DeviceStatus.READY) {
                // A lost sensor means the reference/field origin can no longer be trusted.
                originSet = false
                fieldEstimate = false
                clearPresets()
                null
            } else {
                if (!originSet) {
                    loc.setPose(Pose.zero())
                    loc.update()
                    originSet = true
                    fieldEstimate = false
                    originLabel = "Relative to Pinpoint recovery"
                }
                val p = loc.pose()
                if (PoseFeedback.valid(p)) p else {
                    originSet = false
                    fieldEstimate = false
                    clearPresets()
                    localizationMessage = "Invalid pose"
                    null
                }
            }
        } catch (e: RuntimeException) {
            localizationFailed(e)
            null
        }
    }

    override fun loop() {
        val pose = readPose()
        // One change per press, not 50 changes per second. Change only when not shooting.
        if (!gamepad1.right_bumper && !gamepad1.left_bumper) {
            if (gamepad1.dpad_up && !previousUp) target = (target + speedStep).coerceIn(minTarget, maxTarget)
            if (gamepad1.dpad_down && !previousDown) target = (target - speedStep).coerceIn(minTarget, maxTarget)
        }
        previousUp = gamepad1.dpad_up
        previousDown = gamepad1.dpad_down
        val forward = -gamepad1.left_stick_y.toDouble()
        val strafe = gamepad1.left_stick_x.toDouble()
        val manualTurn = gamepad1.right_stick_x.toDouble()
        val buttons = booleanArrayOf(gamepad1.a, gamepad1.x, gamepad1.b)
        val idleControls = abs(forward) < 0.08 && abs(strafe) < 0.08 && abs(manualTurn) < 0.08 &&
            !gamepad1.right_bumper && !gamepad1.left_bumper && !gamepad1.y &&
            !gamepad1.dpad_up && !gamepad1.dpad_down && buttons.count { it } == 1 &&
            abs(gamepad1.right_trigger) < 0.08 && abs(gamepad1.left_trigger) < 0.08
        val now = System.nanoTime()
        for (i in buttons.indices) {
            val action = presses[i].update(buttons[i], now, pose, idleControls)
            if (action == 2 && pose != null) {
                presets[i] = ShotPreset(Pose(pose.x(), pose.y(), pose.heading()), target)
                selected = i
                presetMessage = "${presetNames[i]} saved: pose and speed"
            } else if (action == 1 && !gamepad1.right_bumper && !gamepad1.left_bumper && !gamepad1.y) {
                val preset = presets[i]
                if (preset != null && pose != null) {
                    selected = i
                    target = preset.velocity.coerceIn(minTarget, maxTarget)
                    presetMessage = "${presetNames[i]} recalled"
                } else presetMessage = "${presetNames[i]} empty/unavailable; hold to save"
            } else if (action == 3) presetMessage = "Save rejected: hold still with controls released"
        }
        val ref = presets.getOrNull(selected)?.pose
        var turn = manualTurn
        var aligned = false
        val assistRequested = aimEnabled && gamepad1.y && buttons.none { it }
        if (assistRequested && turnSign in listOf(-1, 1) && pose != null && ref != null &&
            abs(forward) < 0.08 && abs(strafe) < 0.08 && abs(manualTurn) < 0.08 &&
            hypot(ref.x()-pose.x(), ref.y()-pose.y()) <= 4.0) {
            val error = PoseFeedback.angleError(ref.heading(), pose.heading())
            aligned = abs(error) <= Math.toRadians(3.0)
            turn = if (aligned) 0.0 else (turnSign * 0.6 * error).coerceIn(-0.22, 0.22)
            mecanumDrive(0.0, 0.0, turn)
            telemetry.addData("Reference aim", if (aligned) "Heading aligned; driver verifies shot" else "Turning; release Y to cancel")
        } else {
            // The same robot-centric drive equations as the existing TeleOp.
            mecanumDrive(forward, strafe, turn)
            if (assistRequested) telemetry.addData("Reference aim", "Unavailable; release Y for manual shooting")
        }

        var intakePower = (gamepad1.right_trigger - gamepad1.left_trigger).toDouble()
        when {
            gamepad1.right_bumper -> launcher.setVelocity(target)
            gamepad1.left_bumper -> launcher.setVelocity(-600.0)
            else -> launcher.setVelocity(0.0)
        }
        val actual = launcher.velocity
        // Same threshold concept as original: 1250 target -> 1200 minimum. Y never fires a shot.
        val canFeed = gamepad1.right_bumper && actual > target - 50.0 && (!(aimEnabled && gamepad1.y) || aligned)
        windmill.power = if (canFeed) 1.0 else 0.0
        if (canFeed) intakePower += 0.5
        intakePower = intakePower.coerceIn(-1.0, 1.0)
        intake.power = intakePower
        leftIntake.power = intakePower
        rightIntake.power = intakePower

        telemetry.addData("Target (ticks/sec)", "%.0f", target)
        telemetry.addData("Actual (ticks/sec)", "%.0f", actual)
        telemetry.addData("Feeder", if (canFeed) "Feeding" else "Off")
        telemetry.addData("Pinpoint", localizationMessage)
        if (pose != null) {
            telemetry.addData("Position origin", originLabel)
            PoseFeedback.show(telemetry, pose, fieldEstimate)
            ref?.let { PoseFeedback.showReference(telemetry, pose, it) }
            val nearest = presets.indices.filter { presets[it] != null }.minByOrNull { i ->
                val p = presets[i]!!.pose
                hypot(p.x()-pose.x(), p.y()-pose.y())
            }
            for (i in presets.indices) {
                val shot = presets[i]
                telemetry.addData("Preset ${presetNames[i]}", if (shot == null) "Empty" else
                    "%.1f in away | %.0f ticks/s%s".format(hypot(shot.pose.x()-pose.x(), shot.pose.y()-pose.y()),
                        shot.velocity, if (i == nearest) " (nearest)" else ""))
            }
            presets.getOrNull(selected)?.let { shot ->
                telemetry.addData("Selected preset", presetNames[selected])
                telemetry.addData("Saved X/Y/heading/speed", "%.3f / %.3f / %.2f / %.0f".format(
                    shot.pose.x(), shot.pose.y(), Math.toDegrees(shot.pose.heading()), shot.velocity))
                telemetry.addData("Preset AUTO code", autoOrigin)
            }
        }
        telemetry.addData("Preset status", presetMessage)
        telemetry.addData("Controls", "A/X/B tap: recall; hold 2s: save; D-pad: speed; RB: shoot")
        telemetry.update()
    }

    private fun mecanumDrive(forward: Double, strafe: Double, rotate: Double) {
        val a = forward + strafe + rotate
        val b = forward - strafe - rotate
        val c = forward - strafe + rotate
        val d = forward + strafe - rotate
        val scale = maxOf(1.0, abs(a), abs(b), abs(c), abs(d))
        lf.power = a / scale
        rf.power = b / scale
        lb.power = c / scale
        rb.power = d / scale
    }

    override fun stop() {
        // Explicit stop for the new mode; the old mode is unchanged.
        if (::lf.isInitialized) lf.power = 0.0
        if (::rf.isInitialized) rf.power = 0.0
        if (::lb.isInitialized) lb.power = 0.0
        if (::rb.isInitialized) rb.power = 0.0
        if (::intake.isInitialized) intake.power = 0.0
        if (::launcher.isInitialized) launcher.power = 0.0
        if (::windmill.isInitialized) windmill.power = 0.0
        if (::leftIntake.isInitialized) leftIntake.power = 0.0
        if (::rightIntake.isInitialized) rightIntake.power = 0.0
    }
}
