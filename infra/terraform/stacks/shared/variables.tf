variable "region" {
  type    = string
  default = "ap-southeast-2"
}

variable "budget_email" {
  description = "Where the budget alerts go. Set ONLY in the git-ignored budget.auto.tfvars (never committed)."
  type        = string
  sensitive   = true
  validation {
    condition     = can(regex("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$", var.budget_email))
    error_message = "budget_email must be an email address."
  }
}
