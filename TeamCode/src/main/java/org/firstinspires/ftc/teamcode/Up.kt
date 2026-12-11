package org.firstinspires.ftc.teamcode

import com.acmerobotics.dashboard.FtcDashboard
import com.acmerobotics.dashboard.config.Config
import com.acmerobotics.dashboard.telemetry.MultipleTelemetry
import com.pedropathing.api.Paths.*
import com.pedropathing.api.PoseFactory
import com.pedropathing.follower.Follower
import com.pedropathing.paths.Path
import com.pedropathing.ivy.Command
import com.pedropathing.ivy.Scheduler
import com.pedropathing.ivy.Scheduler.schedule
import com.pedropathing.ivy.groups.Groups.sequential
import com.pedropathing.ivy.pedro.PedroCommands.follow
import com.qualcomm.robotcore.eventloop.opmode.Autonomous
import com.qualcomm.robotcore.eventloop.opmode.LinearOpMode

/** The original UP only drives. Opt in to a start-position shot after verifying its aim. */
@Config
object UpTuning {
    @JvmField var SHOOT_AT_START = true
    @JvmField var LAUNCHER_VELOCITY = 1700.0
    @JvmField var SPIN_UP_SECONDS = 10.0
    @JvmField var WINDMILL_SECONDS = 5.0
    @JvmField var HOLD_SHOOTING_POSE = false
    // Only change if the robot is physically placed at this heading before INIT.
    @JvmField var START_HEADING_DEGREES = -90.0
}

@Autonomous(name = "UP", group = "Autonomous",
    preselectTeleOp = "Mec BioBuzz Pinpoint")
class UpAutonomous : LinearOpMode() {
    private lateinit var follower: Follower
    private val poseFactory = PoseFactory.degrees()
    private val path1 = poseFactory.of(57.8316, 35.0495, -90.0)
    private val point2 = poseFactory.of(14.2345, 37.1768, -90.0)
    private val point3 = poseFactory.of(20.309, 85.0934, -90.0)
    private val point4 = poseFactory.of(13.4739, 93.8444, -90.0)

    private fun autoRoutine(first: Path): Command = sequential(
        follow(follower, first),
        follow(follower, path2()),
        follow(follower, path3()),
        follow(follower, path4())
    )

    override fun runOpMode() {
        MatchPose.clear()
        telemetry = MultipleTelemetry(telemetry, FtcDashboard.getInstance().telemetry)
        val startHeading = UpTuning.START_HEADING_DEGREES.takeIf { it.isFinite() } ?: -90.0
        val start = poseFactory.of(57.0, 3.9605, startHeading)
        val holdWhileShooting = UpTuning.HOLD_SHOOTING_POSE
        val shooter = if (UpTuning.SHOOT_AT_START) AutoShooter(this,
            AutoShotSettings.fromDashboard(
                UpTuning.LAUNCHER_VELOCITY,
                UpTuning.SPIN_UP_SECONDS,
                UpTuning.WINDMILL_SECONDS,
                requiredTags = 0
            )) else null
        try {
            Scheduler.reset()
            follower = AutoPoseTracker.createFollower(hardwareMap)
            follower.setPose(start)
            follower.update()
            val tracker = AutoPoseTracker(follower, hardwareMap, telemetry, "UP")
            shooter?.prepare()
            telemetry.addData("Status", "Place at UP start; keep still")
            telemetry.addData("Shooting", if (shooter == null) "Disabled (original UP)" else "Start-position shot enabled")
            tracker.showInit()
            telemetry.update()
            waitForStart()
            if (!opModeIsActive()) return
            tracker.begin(start)
            if (shooter != null && holdWhileShooting) follower.hold(start)
            val shotResult = shooter?.shoot { tracker.update() } ?: "Shooting disabled"
            if (!opModeIsActive()) return
            // Original path when heading is -90; interpolate only if a different start was chosen.
            val first = if (startHeading == -90.0) line(start, path1).constant(path1)
                else line(start, path1).linear(start, path1)
            schedule(autoRoutine(first))
            while (opModeIsActive()) {
                tracker.updateDriving(this)
                if (!opModeIsActive()) break
                Scheduler.execute()
                telemetry.addData("Shot result", shotResult)
                if (follower.currentPath() != null) {
                    telemetry.addData("Current path distance remaining", follower.distanceToEndpoint())
                    telemetry.addData("Path number", follower.pathIndex())
                }
                telemetry.update()
                sleep(20)
            }
        } catch (e: LocalizationFault) {
            MatchPose.clear()
            try { if (::follower.isInitialized) AutoPoseTracker.stop(follower) } finally { shooter?.close() }
            AutoPoseTracker.reportStopped(this, "UP", e)
        } catch (e: RuntimeException) {
            // A failed run cannot be a trusted position handoff. Preserve the SDK error.
            MatchPose.clear()
            throw e
        } finally {
            try { if (::follower.isInitialized) AutoPoseTracker.stop(follower) } finally { shooter?.close() }
        }
    }

    private fun path2(): Path = line(path1, point2).constant(point2)
    private fun path3(): Path = line(point2, point3).constant(point3)
    private fun path4(): Path = line(point3, point4).constant(point4)
}
