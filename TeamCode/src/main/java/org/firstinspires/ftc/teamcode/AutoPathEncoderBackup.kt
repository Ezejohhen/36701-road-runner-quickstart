package org.firstinspires.ftc.teamcode

import com.qualcomm.robotcore.eventloop.opmode.Autonomous
import com.qualcomm.robotcore.eventloop.opmode.LinearOpMode
import com.qualcomm.robotcore.hardware.CRServo
import com.qualcomm.robotcore.hardware.DcMotor
import com.qualcomm.robotcore.hardware.DcMotorEx
import com.qualcomm.robotcore.hardware.DcMotorSimple
import com.qualcomm.robotcore.util.ElapsedTime
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

@Autonomous(name = "AutoPathEncoderBackup", group = "Autonomous")
class AutoPathEncoderBackup : LinearOpMode() {
    companion object {
        // Stock BIOBUZZ: 96 mm wheels, 312 RPM motors, 30:30 gears / 10:10 sprockets.
        private const val WHEEL_DIAMETER_INCHES = 96.0 / 25.4
        private const val TICKS_PER_WHEEL_REV = 537.7
        // Stock CAD wheel centers are at +/-201 mm. Tune for tire scrub on your floor.
        private const val TRACK_WIDTH_INCHES = 402.0 / 25.4
        private const val DRIVE_POWER = 0.1
        private const val TURN_POWER = 0.25
        private const val POSITION_TOLERANCE_TICKS = 12
        // Preserve the reverse travel requested by the original reverseTangent paths.
        private const val DRIVE_BACKWARDS = true
    }

    private data class Waypoint(val x: Double, val y: Double, val heading: Double)

    private lateinit var leftDrive: DcMotorEx
    private lateinit var rightDrive: DcMotorEx

    override fun runOpMode() {
        val launcher = hardwareMap.get(DcMotorEx::class.java, "launcher")
        val windmillServo = hardwareMap.get(CRServo::class.java, "windmill")
        leftDrive = hardwareMap.get(DcMotorEx::class.java, "left_drive")
        rightDrive = hardwareMap.get(DcMotorEx::class.java, "right_drive")

        // Coordinates are inches; headings are degrees, counterclockwise from +X.
        val start = Waypoint(57.5445, 5.3862, -90.0)
        val waypoints = listOf(
            Waypoint(57.6633, 10.4563, -91.342),
            Waypoint(5.8671, 89.4321, -56.7412)
        )

        try {
            launcher.power = 0.0
            windmillServo.power = 0.0
            launcher.mode = DcMotor.RunMode.RUN_USING_ENCODER
            leftDrive.power = 0.0
            rightDrive.power = 0.0
            // Match the working TeleOp motor directions.
            leftDrive.direction = DcMotorSimple.Direction.FORWARD
            rightDrive.direction = DcMotorSimple.Direction.REVERSE
            for (motor in listOf(leftDrive, rightDrive)) {
                motor.zeroPowerBehavior = DcMotor.ZeroPowerBehavior.BRAKE
                motor.mode = DcMotor.RunMode.STOP_AND_RESET_ENCODER
                motor.mode = DcMotor.RunMode.RUN_USING_ENCODER
                motor.setTargetPositionTolerance(POSITION_TOLERANCE_TICKS)
            }

            telemetry.addData("Status", "Ready: shoot, then drive backwards through waypoints")
            telemetry.addData("Start", "Place robot at the configured start pose")
            telemetry.update()
            waitForStart()
            if (!opModeIsActive()) return

            launcher.setVelocity(70.0)
            sleep(5000)
            if (!opModeIsActive()) return
            windmillServo.power = -1.0
            sleep(5000)
            windmillServo.power = 0.0
            launcher.power = 0.0
            if (!opModeIsActive()) return

            var previous = start
            for ((index, waypoint) in waypoints.withIndex()) {
                if (!driveToWaypoint(previous, waypoint, "Waypoint ${index + 1}")) return
                previous = waypoint
            }
            telemetry.addData("Status", "Complete")
            telemetry.update()
        } finally {
            // Attempt every shutdown even if a hardware write throws.
            try {
                windmillServo.power = 0.0
            } finally {
                try {
                    launcher.power = 0.0
                } finally {
                    try {
                        leftDrive.power = 0.0
                    } finally {
                        rightDrive.power = 0.0
                    }
                }
            }
        }
    }

    private fun driveToWaypoint(from: Waypoint, to: Waypoint, label: String): Boolean {
        val dx = to.x - from.x
        val dy = to.y - from.y
        val distance = hypot(dx, dy)
        if (distance < 0.01) return turn(normalizeDegrees(to.heading - from.heading), label)
        val travelHeading = Math.toDegrees(atan2(dy, dx)) + if (DRIVE_BACKWARDS) 180.0 else 0.0
        if (!turn(normalizeDegrees(travelHeading - from.heading), "$label: face travel")) return false
        val signedDistance = if (DRIVE_BACKWARDS) -distance else distance
        if (!moveWheels(signedDistance, signedDistance, DRIVE_POWER, "$label: drive")) return false
        return turn(normalizeDegrees(to.heading - travelHeading), "$label: final heading")
    }

    private fun normalizeDegrees(degrees: Double): Double =
        ((degrees + 180.0) % 360.0 + 360.0) % 360.0 - 180.0

    private fun turn(degrees: Double, label: String): Boolean {
        val wheelTravel = Math.toRadians(degrees) * TRACK_WIDTH_INCHES / 2.0
        return moveWheels(-wheelTravel, wheelTravel, TURN_POWER, label)
    }

    private fun moveWheels(leftInches: Double, rightInches: Double, power: Double, label: String): Boolean {
        if (!opModeIsActive()) return false
        val ticksPerInch = TICKS_PER_WHEEL_REV / (Math.PI * WHEEL_DIAMETER_INCHES)
        leftDrive.targetPosition = leftDrive.currentPosition + (leftInches * ticksPerInch).roundToInt()
        rightDrive.targetPosition = rightDrive.currentPosition + (rightInches * ticksPerInch).roundToInt()
        leftDrive.mode = DcMotor.RunMode.RUN_TO_POSITION
        rightDrive.mode = DcMotor.RunMode.RUN_TO_POSITION
        val timer = ElapsedTime()
        // Bound every move so a disconnected encoder cannot block the routine forever.
        val timeoutSeconds = 3.0 + max(abs(leftInches), abs(rightInches)) / 6.0
        try {
            while (opModeIsActive()) {
                val leftDone = abs(leftDrive.targetPosition - leftDrive.currentPosition) <= POSITION_TOLERANCE_TICKS
                val rightDone = abs(rightDrive.targetPosition - rightDrive.currentPosition) <= POSITION_TOLERANCE_TICKS
                if (leftDone && rightDone) return true
                if (timer.seconds() >= timeoutSeconds) {
                    telemetry.addData("Status", "$label timed out; routine stopped")
                    telemetry.update()
                    return false
                }
                leftDrive.power = if (leftDone) 0.0 else power
                rightDrive.power = if (rightDone) 0.0 else power
                telemetry.addData("Status", label)
                telemetry.addData("Left ticks", "%d / %d", leftDrive.currentPosition, leftDrive.targetPosition)
                telemetry.addData("Right ticks", "%d / %d", rightDrive.currentPosition, rightDrive.targetPosition)
                telemetry.update()
                sleep(20)
            }
            return false
        } finally {
            try {
                leftDrive.power = 0.0
                leftDrive.mode = DcMotor.RunMode.RUN_USING_ENCODER
            } finally {
                rightDrive.power = 0.0
                rightDrive.mode = DcMotor.RunMode.RUN_USING_ENCODER
            }
        }
    }
}

