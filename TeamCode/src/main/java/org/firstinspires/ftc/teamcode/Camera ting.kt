package org.firstinspires.ftc.teamcode

    import com.qualcomm.robotcore.eventloop.opmode.LinearOpMode
    import com.qualcomm.robotcore.eventloop.opmode.OpMode
    import com.qualcomm.robotcore.eventloop.opmode.TeleOp
    import org.firstinspires.ftc.robotcore.external.hardware.camera.WebcamName
    import org.firstinspires.ftc.vision.VisionPortal
    import org.firstinspires.ftc.vision.apriltag.AprilTagProcessor

    @TeleOp(name = "AprilTag Webcam Kotlin", group = "Concept")
    class AprilTagWebcamKotlin : LinearOpMode() {

        override fun runOpMode() {
          val aprilTag = AprilTagProcessor.Builder().build()

            val visionPortal = VisionPortal.Builder().setCamera(hardwareMap.get(WebcamName::class.java, "Webcam 1"))
                .addProcessor(aprilTag)
                .build()

            telemetry.addLine("Waiting for start...")
            telemetry.update()

            waitForStart()

            while (opModeIsActive()) {
                val detections = aprilTag.detections

                telemetry.addData("Tags Detected", detections.size)

                for (detection in detections) {
                    val id = detection.metadata?.id ?: -1
                    telemetry.addData("ID", id)
                    detection.ftcPose?.let { pose ->
                       telemetry.addData("Range (in)", "%.1f".format(pose.range))
                        telemetry.addData("Bearing (deg)",  "%.1f".format(pose.bearing))
                        telemetry.addData("Yaw (deg)", "%.1f".format(pose.yaw))

                      if  (id == 1) {
                        telemetry.addLine("Tag 1 action triggered!")
                          println ("should shoot ball but i dont feel like it")
                        }
                    }

                }
                telemetry.update()

            }
            visionPortal.close()
        }


    }