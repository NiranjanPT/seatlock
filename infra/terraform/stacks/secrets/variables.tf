variable "region" {
  type    = string
  default = "ap-southeast-2"
}

# ephemeral: Terraform refuses to write these to the state or a plan file. Set only by scripts/aws.sh (TF_VAR_*), never in
# a tfvars file. The limits are the ones auth-service checks at startup: a bad value fails here, not in prod.
variable "jwt_secret" {
  type      = string
  sensitive = true
  ephemeral = true
  validation {
    condition     = length(var.jwt_secret) >= 32
    error_message = "jwt_secret needs at least 32 characters (HS256: 256 bits)."
  }
}

variable "db_password" {
  type      = string
  sensitive = true
  ephemeral = true
  validation {
    condition     = length(var.db_password) >= 16
    error_message = "db_password needs at least 16 characters."
  }
}

variable "admin_email" {
  type      = string
  sensitive = true
  ephemeral = true
  validation {
    condition     = can(regex("^[^@\\s]+@[^@\\s]+$", var.admin_email))
    error_message = "admin_email must be an email address."
  }
}

variable "admin_password" {
  type      = string
  sensitive = true
  ephemeral = true
  validation {
    condition     = length(var.admin_password) >= 8 && length(var.admin_password) <= 72
    error_message = "admin_password must have 8 to 72 characters (BCrypt's limit)."
  }
}
