package org.firstinspires.ftc.teamcode

import com.pedropathing.api.Paths.*
import com.pedropathing.api.Paths
import com.pedropathing.api.PoseFactory
import com.pedropathing.follower.Follower
import com.pedropathing.math.Pose
import com.pedropathing.paths.Path
import com.pedropathing.ivy.Command
import com.pedropathing.ivy.Scheduler
import com.pedropathing.ivy.Scheduler.schedule
import com.pedropathing.ivy.commands.Commands.*
import com.pedropathing.ivy.groups.Groups.sequential
import com.pedropathing.ivy.pedro.PedroCommands.follow
import com.qualcomm.robotcore.eventloop.opmode.Autonomous
import com.qualcomm.robotcore.eventloop.opmode.LinearOpMode
import com.qualcomm.robotcore.hardware.CRServo
import org.firstinspires.ftc.teamcode.pedro.Constants
import org.firstinspires.ftc.vision.apriltag.AprilTagProcessor
import org.firstinspires.ftc.vision.VisionPortal
import org.firstinspires.ftc.robotcore.external.hardware.camera.WebcamName

@Autonomous(name = "Down", group = "Autonomous")
class AutoPath : LinearOpMode() {

    private lateinit var follower: Follower

    private val poseFactory = PoseFactory.degrees()

    private val start = poseFactory.of(61.4652, 131.2036, 90.0)
    private val path1 = poseFactory.of(14.7737, 117.7397, 90.0)
    private var windmillServo: CRServo? = null

    // Autonomous routine
    fun autoRoutine(): Command = sequential(
        follow(follower, path1())
    )
    private lateinit var aprilTag: AprilTagProcessor
    private lateinit var visionPortal: VisionPortal

    override fun runOpMode() {
        Scheduler.reset()
        follower = Constants.create(hardwareMap)
        follower.setPose(start)
        follower.update()
        aprilTag = AprilTagProcessor.easyCreateWithDefaults()
        visionPortal = VisionPortal.easyCreateWithDefaults(
            hardwareMap.get(WebcamName::class.java, "Webcam 1"),
            aprilTag

        )
        initAprilTag()
        windmillServo = hardwareMap.get<CRServo?>(CRServo::class.java, "windmillServo")
        windmillServo?.setPower(0.0)

        waitForStart()
        schedule(autoRoutine())

        while (opModeIsActive()) {
            follower.update()
            Scheduler.execute()

            telemetry.addData("x", follower.pose().x())
            telemetry.addData("y", follower.pose().y())
            telemetry.addData("heading", follower.pose().heading())

            if (follower.currentPath() != null) {
                telemetry.addData("Current path distance remaining", follower.distanceToEndpoint())
                telemetry.addData("Path number", follower.pathIndex())
            }

            telemetry.addData("Tags Visible", aprilTag.detections.size)
            telemetry.addData("Can Fire", canSeeTarget())
            if (canSeeTarget()) {
                fire()
            } else {
                stopFiring()
            }
            telemetry.update()
        }
    }
    fun canSeeTarget(): Boolean {
        return aprilTag.detections.size >=4
    }
    fun fire() {
        windmillServo?.setPower(1.0)
    }

    fun stopFiring() {
        windmillServo?.setPower(0.0)
    }

    /*if (canSeeTag()) {
        windmillServo.setPower(1.0)
    } else {
        windmillServo.setPower(0.0)
    }*/
    private fun initAprilTag() {}
        // Create the AprilTag processor.

    fun path1(): Path = Paths.line(start, path1).constant(path1)
}
