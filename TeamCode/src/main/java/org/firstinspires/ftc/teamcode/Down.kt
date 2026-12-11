package org.firstinspires.ftc.teamcode

import com.acmerobotics.dashboard.FtcDashboard
import com.acmerobotics.dashboard.config.Config
import com.acmerobotics.dashboard.telemetry.MultipleTelemetry
import com.pedropathing.api.Paths
import com.pedropathing.api.PoseFactory
import com.pedropathing.follower.Follower
import com.pedropathing.ivy.Scheduler
import com.pedropathing.ivy.Scheduler.schedule
import com.pedropathing.ivy.pedro.PedroCommands.follow
import com.qualcomm.robotcore.eventloop.opmode.Autonomous
import com.qualcomm.robotcore.eventloop.opmode.LinearOpMode
import com.pedropathing.ivy.groups.Groups.sequential

/** Edit in FTC Dashboard BEFORE INIT, then save proven values here for competition. */
@Config
object DownTuning {
    @JvmField var LAUNCHER_VELOCITY = 1600.0
    @JvmField var LAUNCHER_P = 40.0
    @JvmField var LAUNCHER_I = 0.0
    @JvmField var LAUNCHER_D = 0.0
    @JvmField var LAUNCHER_F = 15.0
    @JvmField var SPIN_UP_SECONDS = 10.0
    @JvmField var REQUIRED_TAG_COUNT = 2
    @JvmField var WINDMILL_POWER = -1.0
    @JvmField var WINDMILL_SECONDS = 5.0
    // Proposed starting tolerance, in encoder ticks/sec. Verify actual velocity on the robot.
    @JvmField var VELOCITY_TOLERANCE = 150.0
    @JvmField var SHOOT_ENABLED = false
    @JvmField var PAUSE_FEED_ON_SPEED_DROP = false
    // Leave off until Pedro's Pose, Line and Hold tests all pass.
    @JvmField var HOLD_SHOOTING_POSE = false
}

@Autonomous(name = "Down", group = "Autonomous",
    preselectTeleOp = "Mec BioBuzz Pinpoint")
class AutoPath : LinearOpMode() {
    override fun runOpMode() {
        MatchPose.clear()
        telemetry = MultipleTelemetry(telemetry, FtcDashboard.getInstance().telemetry)
        val poses = PoseFactory.degrees()
        // Team's existing coordinates and heading; unchanged.
        val start = poses.of(61.4652, 131.2036, 90.0)
        val waypoint = poses.of(54.46, 122.02, 90.0)
        val parking = poses.of(13.34, 119.25, 90.0)
        val holdWhileShooting = DownTuning.HOLD_SHOOTING_POSE
        val shooter = if (DownTuning.SHOOT_ENABLED) AutoShooter(this,
            AutoShotSettings.fromDashboard(DownTuning.LAUNCHER_VELOCITY,
                DownTuning.SPIN_UP_SECONDS, DownTuning.WINDMILL_SECONDS)) else null
        var activeFollower: Follower? = null
        try {
            Scheduler.reset()
            val follower = AutoPoseTracker.createFollower(hardwareMap)
            activeFollower = follower
            follower.setPose(start)
            follower.update()
            val tracker = AutoPoseTracker(follower, hardwareMap, telemetry, "Down")
            shooter?.prepare()
            telemetry.addData("Status", "Place at Down start; keep still")
            tracker.showInit()
            telemetry.update()
            waitForStart()
            if (!opModeIsActive()) return
            // Physical placement must match the start; this establishes the field origin.
            tracker.begin(start)
            if (shooter != null && holdWhileShooting) follower.hold(start)
            val shotResult = shooter?.shoot { tracker.update() } ?: "Shooting disabled"
            if (!opModeIsActive()) return
            // Keep the students' original path and heading. No new route is assumed safe.
            schedule(sequential(follow(follower, Paths.line(start, waypoint).constant(waypoint)), follow(follower, Paths.line(waypoint, parking).constant(parking))))
            while (opModeIsActive()) {
                tracker.updateDriving(this)
                if (!opModeIsActive()) break
                Scheduler.execute()
                telemetry.addData("Status", "Parking / holding end")
                telemetry.addData("Shot result", shotResult)
                if (follower.currentPath() != null) {
                    telemetry.addData("Distance remaining", follower.distanceToEndpoint())
                    telemetry.addData("Path number", follower.pathIndex())
                }
                telemetry.update()
                sleep(20)
            }
        } catch (e: LocalizationFault) {
            MatchPose.clear()
            try { activeFollower?.let { AutoPoseTracker.stop(it) } } finally { shooter?.close() }
            AutoPoseTracker.reportStopped(this, "Down", e)
        } catch (e: RuntimeException) {
            // A failed run cannot be a trusted position handoff. Preserve the SDK error.
            MatchPose.clear()
            throw e
        } finally {
            try { activeFollower?.let { AutoPoseTracker.stop(it) } } finally { shooter?.close() }
        }
    }
}
