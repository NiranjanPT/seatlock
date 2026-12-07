output "schedule_name" {
  value = var.enabled ? aws_scheduler_schedule.nightly_stop[0].name : null
}

output "alarm_name" {
  value = var.enabled ? aws_cloudwatch_metric_alarm.idle_stop[0].alarm_name : null
}
