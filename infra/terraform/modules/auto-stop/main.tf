# Two safety nets that stop the instance when it was forgotten, so a forgotten demo costs hours, not days.
# Both act on this one instance only, and both are free (Scheduler: 14 M invocations/month free; CloudWatch: 10 alarms).
# A stop done here is not known to Terraform's `running` variable: scripts/aws.sh reads the real state before every
# plan and rewrites running.auto.tfvars, so the next apply never starts the instance again by surprise.

# 1. Every night at 01:30 India time (the operator's time zone), whatever it is doing
resource "aws_scheduler_schedule" "nightly_stop" {
  count                        = var.enabled ? 1 : 0
  name                         = "${var.name}-nightly-stop"
  description                  = "Stops the SeatLock k3s instance every night (forgotten-instance safety net)"
  schedule_expression          = var.schedule_expression
  schedule_expression_timezone = var.schedule_timezone
  # Paused = the schedule stays, it just does not fire (a long session past 01:30); the idle alarm keeps watching
  state = var.paused ? "DISABLED" : "ENABLED"

  flexible_time_window {
    mode = "OFF"
  }

  target {
    # EventBridge Scheduler's universal target: the EC2 API's StopInstances, no Lambda needed
    arn      = "arn:aws:scheduler:::aws-sdk:ec2:stopInstances"
    role_arn = aws_iam_role.scheduler[0].arn
    input    = jsonencode({ InstanceIds = [var.instance_id] })
    retry_policy {
      maximum_retry_attempts       = 3
      maximum_event_age_in_seconds = 3600
    }
  }
}

data "aws_iam_policy_document" "assume_scheduler" {
  statement {
    actions = ["sts:AssumeRole"]
    principals {
      type        = "Service"
      identifiers = ["scheduler.amazonaws.com"]
    }
    # Only schedules of this account may use the role (confused-deputy protection)
    condition {
      test     = "StringEquals"
      variable = "aws:SourceAccount"
      values   = [var.account_id]
    }
  }
}

resource "aws_iam_role" "scheduler" {
  count              = var.enabled ? 1 : 0
  name               = "${var.name}-scheduler-stop"
  description        = "EventBridge Scheduler: may stop the SeatLock k3s instance, nothing else"
  assume_role_policy = data.aws_iam_policy_document.assume_scheduler.json
}

data "aws_iam_policy_document" "stop_this_instance" {
  statement {
    actions   = ["ec2:StopInstances"]
    resources = [var.instance_arn]
  }
}

resource "aws_iam_role_policy" "scheduler" {
  count  = var.enabled ? 1 : 0
  name   = "stop-seatlock-instance"
  role   = aws_iam_role.scheduler[0].id
  policy = data.aws_iam_policy_document.stop_this_instance.json
}

# 2. Idle for an hour: average CPU below the threshold for 12 x 5 minutes (basic monitoring) -> stop. The built-in
# EC2 alarm action needs no role. A stopped instance sends no data points: notBreaching keeps the alarm quiet then.
resource "aws_cloudwatch_metric_alarm" "idle_stop" {
  count               = var.enabled ? 1 : 0
  alarm_name          = "${var.name}-idle-stop"
  alarm_description   = "SeatLock k3s instance idle (CPU < ${var.idle_cpu_threshold} % for 60 min): stop it"
  namespace           = "AWS/EC2"
  metric_name         = "CPUUtilization"
  dimensions          = { InstanceId = var.instance_id }
  statistic           = "Average"
  period              = 300
  evaluation_periods  = 12
  datapoints_to_alarm = 12
  threshold           = var.idle_cpu_threshold
  comparison_operator = "LessThanThreshold"
  treat_missing_data  = "notBreaching"
  alarm_actions       = ["arn:aws:automate:${var.region}:ec2:stop"]
}
