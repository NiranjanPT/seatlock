variable "enabled" {
  description = "false = no schedule and no idle alarm"
  type        = bool
}

variable "name" {
  type = string
}

variable "region" {
  type = string
}

variable "account_id" {
  type = string
}

variable "instance_id" {
  type = string
}

variable "instance_arn" {
  type = string
}

variable "schedule_expression" {
  description = "When the nightly stop runs (EventBridge Scheduler cron, in schedule_timezone)"
  type        = string
  default     = "cron(30 1 * * ? *)"
}

variable "schedule_timezone" {
  type    = string
  default = "Asia/Kolkata"
}

variable "idle_cpu_threshold" {
  description = "Average CPU % below which an hour counts as idle (measured idle level of the node: see P16 docs)"
  type        = number
}
