# The app's secrets in SSM Parameter Store (P17), the source of truth for SeatLock prod. External Secrets Operator reads
# them with the node's instance profile and renders the Kubernetes Secrets seatlock-jwt, seatlock-db and seatlock-admin.
#
# Parameter Store, not Secrets Manager: standard parameters are free (Secrets Manager: $0.40 per secret per month), and
# SeatLock does not need its extra features (managed rotation, cross-region replicas).
#
# The VALUES are never in git, in the state or in a plan file:
#   - they arrive as ephemeral variables (scripts/aws.sh reads ~/.config/seatlock/aws, 0600, into TF_VAR_*);
#   - value_wo is a write-only argument: sent to AWS, never stored. So Terraform cannot see that a value changed; the
#     number in secret_versions says so. Rotating = new value in the file + version + 1 (a commit without the value).

locals {
  prefix = "/seatlock/prod"

  # Bump a number to write that secret's current value again. docs/runbooks.md "Rotating a secret" has the whole order.
  secret_versions = {
    jwt-secret     = 1 # one HS256 key for gateway, auth, catalog and booking (Decision 6)
    db-password    = 1 # the PostgreSQL role "seatlock"; needs ALTER ROLE as well
    admin-email    = 1 # the bootstrap admin (Decision 10)
    admin-password = 2
  }

  secret_values = {
    jwt-secret     = var.jwt_secret
    db-password    = var.db_password
    admin-email    = var.admin_email
    admin-password = var.admin_password
  }
}

resource "aws_ssm_parameter" "secret" {
  for_each = local.secret_versions

  name        = "${local.prefix}/${each.key}"
  description = "SeatLock prod, read by External Secrets Operator"
  type        = "SecureString"
  tier        = "Standard"
  # The AWS-managed key: free (a customer-managed key costs $1 per month)
  key_id           = "alias/aws/ssm"
  value_wo         = local.secret_values[each.key]
  value_wo_version = each.value
}

# Not a secret: the PostgreSQL role's name. Here so that all of seatlock-db comes from one place.
resource "aws_ssm_parameter" "db_username" {
  name           = "${local.prefix}/db-username"
  description    = "SeatLock prod, read by External Secrets Operator (not secret)"
  type           = "String"
  tier           = "Standard"
  insecure_value = "seatlock"
}
