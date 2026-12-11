package org.firstinspires.ftc.teamcode

import android.content.Context
import android.content.SharedPreferences
import com.acmerobotics.dashboard.FtcDashboard
import com.acmerobotics.dashboard.config.Config
import com.acmerobotics.dashboard.telemetry.MultipleTelemetry
import com.pedropathing.api.Paths
import com.pedropathing.drivetrain.DrivePowers
import com.pedropathing.follower.Follower
import com.pedropathing.localization.Localizer
import com.pedropathing.localization.MotionState
import com.pedropathing.math.Pose
import com.pedropathing.revhub.drivetrains.Mecanum
import com.pedropathing.revhub.localizers.PinpointLocalizer
import com.pedropathing.algorithm.Foresight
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

@Config
object DriverTuning {
    @JvmField var LAUNCHER_VELOCITY = 1250.0
    @JvmField var SPEED_STEP = 10.0
    @JvmField var MIN_TARGET = 1000.0
    @JvmField var MAX_TARGET = 2000.0
    @JvmField var LAUNCHER_P = 456.0
    @JvmField var LAUNCHER_I = 0.0
    @JvmField var LAUNCHER_D = 0.0
    @JvmField var LAUNCHER_F = 15.0
    @JvmField var FEED_VELOCITY_SHORTFALL = 150.0
    @JvmField var INTAKE_REVERSE_VELOCITY = 200.0
    @JvmField var ENABLE_PRESET_RETURN = true
    // Fraction of Pedro's calibrated maximum PATH speed, not motor power.
    @JvmField var RETURN_MAX_POWER = 0.75
    @JvmField var RETURN_MAX_DISTANCE_IN = 96.0
    // Practice ONLY: place robot at the exact autonomous start before START.
    // 0 = off, 1 = Down (+90), 2 = UP (uses UpTuning heading).
    @JvmField var PRACTICE_START_AUTO = 0
    // Optional explicit custom field anchor for practice. Consumed once at START.
    @JvmField var PRACTICE_CUSTOM_START = false
    @JvmField var PRACTICE_X = 0.0
    @JvmField var PRACTICE_Y = 0.0
    @JvmField var PRACTICE_HEADING_DEG = 0.0
}

internal data class ShotPreset(val pose: Pose, val velocity: Double)

// One preference record per button, committed atomically before success feedback.
// Only trusted field coordinates are persisted; relative practice poses are not.
internal class PresetStore(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("team36701_field_presets_v6", Context.MODE_PRIVATE)
    private fun key(i: Int) = "slot_$i"
    fun load(i: Int): ShotPreset? {
        return try {
            val parts = prefs.getString(key(i), null)?.split(",") ?: return null
            if (parts.size != 5 || parts[0] != "1") return null
            val x = parts[1].toDouble(); val y = parts[2].toDouble()
            val h = parts[3].toDouble(); val v = parts[4].toDouble()
            val p = Pose(x, y, h)
            if (!fieldPoseValid(p) || !v.isFinite() || v <= 0.0) null else ShotPreset(p, v)
        } catch (_: RuntimeException) { null }
    }
    fun save(i: Int, shot: ShotPreset): Boolean {
        if (!fieldPoseValid(shot.pose) || !shot.velocity.isFinite() || shot.velocity <= 0.0) return false
        return try {
            prefs.edit().putString(key(i), "1,${shot.pose.x()},${shot.pose.y()},${shot.pose.heading()},${shot.velocity}").commit()
        } catch (_: RuntimeException) { false }
    }
}

private fun fieldPoseValid(p: Pose): Boolean = PoseFeedback.valid(p) && p.x() in 0.0..144.0 && p.y() in 0.0..144.0

// Follower.update() normally reads the localizer immediately before calculating power.
// Here the OpMode validates exactly one fresh sensor sample first; this adapter gives
// the follower that same sample, avoiding a second unvalidated read while driving.
internal class SampledLocalizer(private val delegate: PinpointLocalizer) : Localizer {
    override fun setPose(pose: Pose) = delegate.setPose(pose)
    override fun state(): MotionState = delegate.state()
    override fun update() { /* sampled explicitly before every follower update */ }
    override fun reset() = delegate.reset()
    fun sample() = delegate.update()
}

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

/** V6: one Pedro drivetrain for manual and assisted driving; backup TeleOp unchanged. */
@TeleOp(name = "Mec BioBuzz Pinpoint", group = "StarterBot")
class PinpointTeleOp : OpMode() {
    private var drive: Mecanum? = null
    private var follower: Follower? = null
    private var localizer: SampledLocalizer? = null
    private var sensor: GoBildaPinpointDriver? = null
    private lateinit var intake: DcMotor
    private lateinit var launcher: DcMotorEx
    private lateinit var windmill: CRServo
    private lateinit var leftIntake: CRServo
    private lateinit var rightIntake: CRServo
    private var store: PresetStore? = null
    private val presets = arrayOfNulls<ShotPreset>(4)
    private val presses = Array(4) { PresetPress() }
    private val names = arrayOf("Cross", "Square", "Circle", "Triangle")
    private var selected = -1
    private var presetMessage = "Hold face button 2s to save; tap to recall"
    private var fieldTrusted = false
    private var originLabel = "No trusted field origin"
    private var status = "Not initialized"
    private var lastFault = "None"
    private var faultCount = 0
    private var faultSince = 0L
    private var lastGood: Pose? = null
    private var lastGoodTime = 0L
    private var target = 1250.0
    private var minTarget = 1000.0
    private var maxTarget = 1700.0
    private var speedStep = 25.0
    private var shortfall = 150.0
    private var returnEnabled = false
    private var returnCap = 0.75
    private var returnRange = 96.0
    private var previousUp = false
    private var previousDown = false
    private var wasReturnHeld = false
    private var returning = false
    private var arrived = false
    private var returnStarted = 0L
    private var lastProgress = 0L
    private var bestDistance = 0.0
    private var bestAngle = 0.0
    private var initialDistance = 0.0
    private var settledSince = 0L
    private var returnMessage = "Hold D-pad left to return"
    private var requireBumperRelease = false

    override fun init() {
        telemetry = MultipleTelemetry(telemetry, FtcDashboard.getInstance().telemetry)
        intake = hardwareMap.get(DcMotor::class.java, "intake")
        launcher = hardwareMap.get(DcMotorEx::class.java, "launcher")
        windmill = hardwareMap.get(CRServo::class.java, "windmillServo")
        leftIntake = hardwareMap.get(CRServo::class.java, "left_intake_servo")
        rightIntake = hardwareMap.get(CRServo::class.java, "right_intake_servo")
        intake.zeroPowerBehavior = DcMotor.ZeroPowerBehavior.BRAKE
        intake.power = 0.0
        launcher.power = 0.0
        launcher.mode = DcMotor.RunMode.RUN_USING_ENCODER
        rightIntake.direction = DcMotorSimple.Direction.REVERSE
        windmill.direction = DcMotorSimple.Direction.REVERSE
        listOf(leftIntake, rightIntake, windmill).forEach { it.power = 0.0 }
        // Same physical drivetrain/motor directions as verified autonomous.
        val d = Mecanum(hardwareMap, Constants.drivetrainConfig)
        drive = d
        d.stop(true)
        try {
            store = PresetStore(hardwareMap.appContext)
            for (i in presets.indices) presets[i] = store?.load(i)
        } catch (e: RuntimeException) { presetMessage = "Storage unavailable: ${e.message}" }
        try {
            sensor = hardwareMap.get(GoBildaPinpointDriver::class.java, "odomitry")
            val loc = SampledLocalizer(PinpointLocalizer(hardwareMap, Constants.localizerConfig))
            localizer = loc
            follower = Follower(loc, d, Foresight(Constants.foresightConfig))
            status = "Keep still; initializing Pinpoint"
        } catch (e: RuntimeException) {
            recordFault("Init: ${e.message}", System.nanoTime(), false)
        }
        init_loop()
    }

    override fun init_loop() {
        // Preview live settings; capture them at START, not INIT.
        telemetry.addData("Live Dashboard velocity", DriverTuning.LAUNCHER_VELOCITY)
        telemetry.addData("Live Dashboard F", DriverTuning.LAUNCHER_F)
        telemetry.addData("Pinpoint", status)
        telemetry.addData("Stored presets", presets.count { it != null })
        telemetry.update()
    }

    override fun start() {
        wasReturnHeld = gamepad1.dpad_left
        if (DriverTuning.MIN_TARGET.isFinite() && DriverTuning.MAX_TARGET.isFinite() &&
            DriverTuning.MIN_TARGET >= 100.0 && DriverTuning.MAX_TARGET >= DriverTuning.MIN_TARGET) {
            minTarget = DriverTuning.MIN_TARGET; maxTarget = DriverTuning.MAX_TARGET
        }
        target = (DriverTuning.LAUNCHER_VELOCITY.takeIf { it.isFinite() } ?: 1250.0).coerceIn(minTarget, maxTarget)
        speedStep = DriverTuning.SPEED_STEP.takeIf { it.isFinite() && it > 0 } ?: 25.0
        shortfall = DriverTuning.FEED_VELOCITY_SHORTFALL.takeIf { it.isFinite() }?.coerceIn(0.0, 300.0) ?: 150.0
        fun gain(value: Double, fallback: Double) = value.takeIf { it.isFinite() && it >= 0.0 } ?: fallback
        launcher.setPIDFCoefficients(DcMotor.RunMode.RUN_USING_ENCODER, PIDFCoefficients(
            gain(DriverTuning.LAUNCHER_P, 40.0), gain(DriverTuning.LAUNCHER_I, 0.0),
            gain(DriverTuning.LAUNCHER_D, 0.0), gain(DriverTuning.LAUNCHER_F, 15.0)))
        returnEnabled = DriverTuning.ENABLE_PRESET_RETURN
        returnCap = DriverTuning.RETURN_MAX_POWER.takeIf { it.isFinite() }?.coerceIn(0.10, 1.0) ?: 0.75
        returnRange = DriverTuning.RETURN_MAX_DISTANCE_IN.takeIf { it.isFinite() }?.coerceIn(6.0, 144.0) ?: 96.0
        val saved = MatchPose.takeRecent()
        val practice = DriverTuning.PRACTICE_START_AUTO
        val custom = DriverTuning.PRACTICE_CUSTOM_START
        DriverTuning.PRACTICE_START_AUTO = 0
        DriverTuning.PRACTICE_CUSTOM_START = false
        val anchor = if (custom) Pose(DriverTuning.PRACTICE_X, DriverTuning.PRACTICE_Y,
            Math.toRadians(DriverTuning.PRACTICE_HEADING_DEG)) else when (practice) {
            1 -> Pose(61.4652, 131.2036, Math.toRadians(90.0))
            2 -> Pose(57.0, 3.9605, Math.toRadians(UpTuning.START_HEADING_DEGREES))
            else -> saved?.pose
        }
        try {
            val loc = localizer ?: return
            loc.sample()
            if (sensor?.deviceStatus != GoBildaPinpointDriver.DeviceStatus.READY) {
                recordFault("Start: ${sensor?.deviceStatus}", System.nanoTime(), false)
                return
            }
            loc.setPose(anchor?.takeIf { fieldPoseValid(it) } ?: Pose.zero())
            loc.sample()
            val p = loc.pose()
            if (sensor?.deviceStatus != GoBildaPinpointDriver.DeviceStatus.READY || !PoseFeedback.valid(p)) {
                recordFault("Start pose not READY/valid", System.nanoTime(), false)
                return
            }
            lastGood = p; lastGoodTime = System.nanoTime()
            fieldTrusted = anchor != null && fieldPoseValid(anchor) && fieldPoseValid(p) &&
                hypot(p.x()-anchor.x(), p.y()-anchor.y()) <= 2.0 &&
                abs(PoseFeedback.angleError(anchor.heading(), p.heading())) <= Math.toRadians(5.0)
            originLabel = if (fieldTrusted) {
                if (custom || practice != 0) "Practice field anchor (verify placement)" else "From ${saved?.autoName} autonomous"
            } else "Relative only; run auto or use a known practice start"
            status = "READY"
        } catch (e: RuntimeException) { recordFault("Start: ${e.message}", System.nanoTime(), false) }
    }

    // Never reset or erase field presets in response to a transient I2C read.
    // Only FAULT_BAD_READ is eligible for brief continuity-checked recovery.
    // Any reset, missing pod, invalid pose, long gap or implausible jump loses trust.
    private fun recordFault(reason: String, now: Long, transient: Boolean) {
        if (faultSince == 0L) { faultSince = now; faultCount++ }
        lastFault = reason; status = reason
        if (!transient || now - lastGoodTime > 250_000_000L) {
            fieldTrusted = false
            originLabel = "Origin lost; re-anchor before assisted return"
        }
    }

    private fun readPose(now: Long): Pose? {
        val loc = localizer ?: return null
        return try {
            loc.sample()
            val device = sensor?.deviceStatus
            if (device != GoBildaPinpointDriver.DeviceStatus.READY) {
                val name = device?.name ?: "UNKNOWN"
                recordFault(name, now, name == "FAULT_BAD_READ")
                return null
            }
            val p = loc.pose()
            val v = loc.velocity()
            if (!PoseFeedback.valid(p) || !v.vx.isFinite() || !v.vy.isFinite() || !v.omega.isFinite()) {
                recordFault("Invalid pose/velocity", now, false); return null
            }
            val previous = lastGood
            if (previous != null && lastGoodTime != 0L) {
                val dt = (now-lastGoodTime)/1e9
                if ((faultSince != 0L && dt > 0.25) ||
                    hypot(p.x()-previous.x(), p.y()-previous.y()) > 3.0 + 120.0*dt ||
                    abs(PoseFeedback.angleError(p.heading(), previous.heading())) > 0.35 + 12.0*dt) {
                    recordFault("Pose discontinuity", now, false)
                }
            }
            // Field estimates beyond the playing surface are not valid return anchors.
            if (fieldTrusted && !fieldPoseValid(p)) recordFault("Pose outside field", now, false)
            lastGood = p; lastGoodTime = now; faultSince = 0L; status = "READY"
            p
        } catch (e: RuntimeException) {
            recordFault("Read: ${e.message ?: e.javaClass.simpleName}", now, false); null
        }
    }

    private fun cancelReturn(reason: String) {
        returning = false; arrived = false; settledSince = 0L
        returnMessage = reason
        try { follower?.stop() } finally { drive?.stop(true) }
    }

    private fun rumble(blips: Int) {
        try { gamepad1.rumbleBlips(blips) } catch (_: RuntimeException) { }
    }

    override fun loop() {
        val now = System.nanoTime()
        val pose = readPose(now)
        val held = gamepad1.dpad_left
        val forward = -gamepad1.left_stick_y.toDouble()
        val strafe = -gamepad1.left_stick_x.toDouble() // Pedro +Y = left
        val turn = -gamepad1.right_stick_x.toDouble() // Pedro +heading = CCW
        val manual = abs(forward) >= 0.08 || abs(strafe) >= 0.08 || abs(turn) >= 0.08 || abs(gamepad1.right_stick_y) >= 0.08
        val buttons = booleanArrayOf(gamepad1.a, gamepad1.x, gamepad1.b, gamepad1.y)
        if (!gamepad1.right_bumper && !gamepad1.left_bumper && !held) {
            if (gamepad1.dpad_up && !previousUp) target = (target+speedStep).coerceIn(minTarget,maxTarget)
            if (gamepad1.dpad_down && !previousDown) target = (target-speedStep).coerceIn(minTarget,maxTarget)
        }
        previousUp = gamepad1.dpad_up; previousDown = gamepad1.dpad_down
        val idle = !manual && !held && !gamepad1.right_bumper && !gamepad1.left_bumper &&
            !gamepad1.dpad_up && !gamepad1.dpad_down && !gamepad1.dpad_right && buttons.count { it } == 1 &&
            abs(gamepad1.left_trigger) < 0.08 && abs(gamepad1.right_trigger) < 0.08
        for (i in buttons.indices) {
            val action = presses[i].update(buttons[i], now, if (fieldTrusted) pose else null, idle)
            if (action == 2 && fieldTrusted && pose != null) {
                val shot = ShotPreset(Pose(pose.x(),pose.y(),pose.heading()), target)
                if (store?.save(i,shot) == true) {
                    presets[i] = shot; selected = i
                    presetMessage = "${names[i]} saved permanently: ${shot.velocity.toInt()} ticks/s"
                    rumble(2)
                } else presetMessage = "Save failed; previous preset retained"
            } else if (action == 1 && !held && !gamepad1.right_bumper && !gamepad1.left_bumper) {
                val shot = presets[i]
                if (shot != null && shot.velocity in minTarget..maxTarget) {
                    selected = i; target = shot.velocity
                    presetMessage = "${names[i]} recalled: ${target.toInt()} ticks/s"
                    rumble(1)
                } else presetMessage = "${names[i]} empty or speed out of range"
            } else if (action == 3) presetMessage = if (!fieldTrusted) "Save rejected: need trusted field position" else "Save rejected: hold still"
        }
        val ref = presets.getOrNull(selected)?.pose
        val permitted = returnEnabled && fieldTrusted && pose != null && ref != null && fieldPoseValid(ref) &&
            follower != null && !manual && buttons.none { it } && !gamepad1.left_bumper &&
            !gamepad1.dpad_up && !gamepad1.dpad_down && !gamepad1.dpad_right
        val distance = if (pose != null && ref != null) hypot(ref.x()-pose.x(),ref.y()-pose.y()) else Double.POSITIVE_INFINITY
        val angle = if (pose != null && ref != null) abs(PoseFeedback.angleError(ref.heading(),pose.heading())) else Double.POSITIVE_INFINITY
        if (held && !wasReturnHeld) {
            if (permitted && pose != null && ref != null && distance <= returnRange) {
                try {
                    val f = follower!!
                    // A zero-length line is not a valid Pedro path. Use hold for rotation only.
                    if (distance <= 2.0) f.hold(ref) else f.follow(Paths.line(pose,ref).linear(pose,ref)
                        .with(Constants.foresightConfig.maxPathSpeed.at(returnCap)))
                    returning = true; arrived = false; settledSince = 0L
                    returnStarted = now; lastProgress = now; bestDistance = distance; bestAngle = angle; initialDistance = distance
                    returnMessage = "Returning with Pedro; release D-pad left to cancel"
                } catch (e: RuntimeException) { cancelReturn("Path failed: ${e.message}") }
            } else returnMessage = "Return unavailable: select preset / check origin, distance and controls"
        }
        if (returning && (!held || !permitted)) cancelReturn("Return cancelled; release D-pad left")
        if (returning && (distance > returnRange + 2.0 || distance > initialDistance + 5.0)) cancelReturn("Moving away; release D-pad left")
        if (returning && !arrived) {
            val velocity = localizer?.velocity()
            val inside = distance <= 2.0 && angle <= Math.toRadians(3.0) && velocity != null &&
                velocity.linSpeed() <= 3.0 && abs(velocity.omega) <= 0.15
            if (inside) {
                if (settledSince == 0L) settledSince = now
                if (now-settledSince >= 250_000_000L) {
                    follower?.stop(); drive?.stop(true)
                    arrived = true; returnMessage = "At preset; verify CELL and press RB"
                }
            } else settledSince = 0L
            if (distance < bestDistance-0.5 || angle < bestAngle-Math.toRadians(4.0)) {
                bestDistance = minOf(bestDistance,distance); bestAngle = minOf(bestAngle,angle); lastProgress = now
            }
            if (!arrived && now-returnStarted >= 8_000_000_000L) cancelReturn("Return timed out")
            else if (!arrived && now-lastProgress >= 2_000_000_000L && settledSince == 0L) cancelReturn("No progress; release D-pad left")
        }
        if (returning && arrived && (distance > 2.0 || angle > Math.toRadians(3.0))) cancelReturn("Position moved; release and retry")
        wasReturnHeld = held
        // Exactly one owner writes motor commands per loop. Manual override is immediate.
        try {
            if (returning && !arrived) follower!!.update()
            else if (returning || (held && !manual)) drive?.stop(true)
            else drive?.drive(DrivePowers(forward,strafe,turn),true)
        } catch (e: RuntimeException) {
            cancelReturn("Drive fault: ${e.message}")
            recordFault("Drive fault: ${e.message}",now,false)
        }
        if (!gamepad1.right_bumper) requireBumperRelease = false
        if (held && !arrived && gamepad1.right_bumper) requireBumperRelease = true
        var intakePower = (gamepad1.right_trigger-gamepad1.left_trigger).toDouble()
        when {
            gamepad1.right_bumper -> launcher.setVelocity(target)
            gamepad1.left_bumper -> launcher.setVelocity(-600.0)
            intakePower > 0.05 -> launcher.setVelocity(
                -DriverTuning.INTAKE_REVERSE_VELOCITY
            )
            else -> launcher.setVelocity(0.0)
        }
        val actual = launcher.velocity
        val canFeed = gamepad1.right_bumper && actual.isFinite() && actual >= target-shortfall &&
            !requireBumperRelease && (!held || (returning && arrived))
        windmill.power = if (canFeed) 1.0 else 0.0
        if (canFeed) intakePower = -1.0
        intakePower = intakePower.coerceIn(-1.0,1.0)
        intake.power = intakePower; leftIntake.power = intakePower; rightIntake.power = intakePower
        telemetry.addData("Target (ticks/sec)", "%.0f", target)
        telemetry.addData("Actual (ticks/sec)", "%.0f", actual)
        telemetry.addData("Feeder", if (canFeed) "Feeding" else "Off")
        telemetry.addData("Pinpoint", status)
        telemetry.addData("Last fault / count", "$lastFault / $faultCount")
        telemetry.addData("Position origin", originLabel)
        telemetry.addData("Field trusted", fieldTrusted && pose != null)
        if (pose != null) PoseFeedback.show(telemetry,pose,fieldTrusted)
        for (i in presets.indices) {
            val shot = presets[i]
            telemetry.addData("Preset ${names[i]}", if (shot == null) "Empty" else
                "%.0f ticks/s%s".format(shot.velocity, if (fieldTrusted && pose != null) " | %.1f in away".format(hypot(shot.pose.x()-pose.x(),shot.pose.y()-pose.y())) else " | position unavailable"))
        }
        presets.getOrNull(selected)?.let { shot ->
            telemetry.addData("Selected preset",names[selected])
            telemetry.addData("Saved X/Y/heading/speed", "%.3f / %.3f / %.2f / %.0f".format(shot.pose.x(),shot.pose.y(),Math.toDegrees(shot.pose.heading()),shot.velocity))
        }
        telemetry.addData("Preset status",presetMessage)
        telemetry.addData("Preset return",returnMessage)
        telemetry.addData("Controls","Face buttons save/recall; hold D-pad left return; RB shoot")
        telemetry.update()
    }

    override fun stop() {
        try { cancelReturn("Stopped") } finally {
            if (::intake.isInitialized) intake.power = 0.0
            if (::launcher.isInitialized) launcher.power = 0.0
            if (::windmill.isInitialized) windmill.power = 0.0
            if (::leftIntake.isInitialized) leftIntake.power = 0.0
            if (::rightIntake.isInitialized) rightIntake.power = 0.0
        }
    }
}
