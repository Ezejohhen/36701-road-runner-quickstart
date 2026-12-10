package org.firstinspires.ftc.teamcode

import com.acmerobotics.dashboard.FtcDashboard
import com.acmerobotics.dashboard.config.Config
import com.acmerobotics.dashboard.telemetry.MultipleTelemetry
import com.qualcomm.robotcore.eventloop.opmode.OpMode
import com.qualcomm.robotcore.eventloop.opmode.TeleOp

@Config
object DashboardCheckTuning {
    @JvmField var TEST_VALUE = 123.0
}

/** No hardware is accessed or commanded. Compare live values on the physical Driver Hub. */
@TeleOp(name = "Dashboard Check (no motors)", group = "Diagnostics")
class DashboardCheck : OpMode() {
    override fun init() {
        telemetry = MultipleTelemetry(telemetry, FtcDashboard.getInstance().telemetry)
        report()
    }
    override fun init_loop() = report()
    override fun loop() = report()
    private fun report() {
        telemetry.addData("Dashboard TEST_VALUE", DashboardCheckTuning.TEST_VALUE)
        telemetry.addData("Live Down velocity", DownTuning.LAUNCHER_VELOCITY)
        telemetry.addData("Live UP velocity", UpTuning.LAUNCHER_VELOCITY)
        telemetry.addData("Live TeleOp velocity", DriverTuning.LAUNCHER_VELOCITY)
        telemetry.update()
    }
}
