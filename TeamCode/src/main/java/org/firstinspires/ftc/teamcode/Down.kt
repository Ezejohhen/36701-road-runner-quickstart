package org.firstinspires.ftc.teamcode

import com.pedropathing.api.Paths
import com.pedropathing.api.PoseFactory
import com.pedropathing.ivy.Scheduler
import com.pedropathing.ivy.Scheduler.schedule
import com.pedropathing.ivy.pedro.PedroCommands.follow
import com.qualcomm.robotcore.eventloop.opmode.Autonomous
import com.qualcomm.robotcore.eventloop.opmode.LinearOpMode
import com.qualcomm.robotcore.hardware.CRServo
import com.qualcomm.robotcore.hardware.DcMotor
import com.qualcomm.robotcore.hardware.DcMotorEx
import com.qualcomm.robotcore.hardware.DcMotorSimple
import com.qualcomm.robotcore.hardware.PIDFCoefficients
import com.qualcomm.robotcore.util.ElapsedTime
import org.firstinspires.ftc.robotcore.external.hardware.camera.WebcamName
import org.firstinspires.ftc.teamcode.pedro.Constants
import org.firstinspires.ftc.vision.VisionPortal
import org.firstinspires.ftc.vision.apriltag.AprilTagProcessor

@Autonomous(name = "Down", group = "Autonomous")
class AutoPath : LinearOpMode() {
    companion object {
        // Tune these on the robot. Velocity is encoder ticks/second; servo power is -1 to 1.
        private const val LAUNCHER_VELOCITY = 1505.0
        private const val SPIN_UP_SECONDS = 10.0
        private const val REQUIRED_TAG_COUNT = 2
        private const val WINDMILL_POWER = -1.0
        // Calibrate this time to feed four balls; a continuous servo cannot count balls.
        private const val WINDMILL_SECONDS = 5.0
        private const val WEBCAM_NAME = "Webcam 1"
        private const val WINDMILL_NAME = "windmillServo"
    }

    override fun runOpMode() {
        val launcher = hardwareMap.get(DcMotorEx::class.java, "launcher")
        val windmill = hardwareMap.get(CRServo::class.java, WINDMILL_NAME)
        var portal: VisionPortal? = null
        try {
            launcher.power = 0.0
            launcher.mode = DcMotor.RunMode.RUN_USING_ENCODER
            launcher.setPIDFCoefficients(DcMotor.RunMode.RUN_USING_ENCODER, PIDFCoefficients(40.0, 0.0, 0.0, 12.5))
            // Match the direction used by the students' autonomous routine.
            windmill.direction = DcMotorSimple.Direction.FORWARD
            windmill.power = 0.0

            val aprilTag = AprilTagProcessor.Builder().build()
            portal = VisionPortal.Builder()
                .setCamera(hardwareMap.get(WebcamName::class.java, WEBCAM_NAME))
                .addProcessor(aprilTag)
                .build()

            Scheduler.reset()
            val follower = Constants.create(hardwareMap)
            val poses = PoseFactory.degrees()
            val start = poses.of(61.4652, 131.2036, -90.0)
            val parking = poses.of(14.7737, 117.7397, -90.0)
            follower.setPose(start)
            follower.update()

            telemetry.addData("Status", "Ready; camera initializing")
            telemetry.update()
            waitForStart()
            if (!opModeIsActive()) return

            launcher.setVelocity(LAUNCHER_VELOCITY)
            val timer = ElapsedTime()
            while (opModeIsActive() && timer.seconds() < SPIN_UP_SECONDS) {
                follower.update()
                telemetry.addData("Status", "Spinning up")
                telemetry.addData("Seconds remaining", "%.1f", SPIN_UP_SECONDS - timer.seconds())
                telemetry.addData("Tags visible", aprilTag.detections.size)
                telemetry.addData("Launcher velocity", launcher.velocity)
                telemetry.update()
                sleep(20)
            }
            if (!opModeIsActive()) return

            // Decide once, after spin-up, using the number of distinct visible tags.
            val tagsVisible = portal.cameraState == VisionPortal.CameraState.STREAMING &&
                aprilTag.detections.map { it.id }.distinct().size >= REQUIRED_TAG_COUNT
            if (tagsVisible) {
                windmill.power = WINDMILL_POWER
                timer.reset()
                while (opModeIsActive() && timer.seconds() < WINDMILL_SECONDS) {
                    follower.update()
                    telemetry.addData("Status", "Four tags visible: feeding balls")
                    telemetry.addData("Launcher velocity", launcher.velocity)
                    telemetry.update()
                    sleep(20)
                }
            }
            windmill.power = 0.0
            launcher.setVelocity(0.0)
            if (!opModeIsActive()) return

            schedule(follow(follower, Paths.line(start, parking).constant(parking)))
            while (opModeIsActive()) {
                follower.update()
                Scheduler.execute()
                telemetry.addData("Status", if (tagsVisible) "Shots complete: parking" else "Fewer than four tags: parking")
                telemetry.addData("x", follower.pose().x())
                telemetry.addData("y", follower.pose().y())
                telemetry.addData("heading", follower.pose().heading())
                if (follower.currentPath() != null) {
                    telemetry.addData("Distance remaining", follower.distanceToEndpoint())
                    telemetry.addData("Path number", follower.pathIndex())
                }
                telemetry.update()
                sleep(20)
            }
        } finally {
            windmill.power = 0.0
            launcher.power = 0.0
            portal?.close()
        }
    }
}
