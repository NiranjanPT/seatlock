# What outlives the prod environment: the ECR repositories with their images, the CI's push permission, and the
# budget alarm. `make aws-destroy` destroys only the prod stack; this one goes only with `make aws-destroy-all`.

locals {
  images = ["gateway", "auth-service", "catalog-service", "booking-service", "notification-service", "frontend"]
}

# ------------------------------------------------------------------------------------------------------------ ECR
# The six repositories were created by hand on 3 Dec 2026: imported, not recreated
import {
  for_each = toset(local.images)
  to       = aws_ecr_repository.app[each.key]
  id       = "seatlock/${each.key}"
}

resource "aws_ecr_repository" "app" {
  for_each = toset(local.images)
  name     = "seatlock/${each.key}"
  # MUTABLE like Nexus: main-latest moves by design. The sha tags are never rewritten by the pipeline (a sha names one
  # build); IMMUTABLE_WITH_EXCLUSION for main-latest is future work.
  image_tag_mutability = "MUTABLE"
  # Refuse to delete a repository that still holds images (aws-destroy-all fails instead of losing them)
  force_delete = false
  image_scanning_configuration {
    # Basic scanning on push is free; Trivy in CI is the gate, this is a second opinion in the console
    scan_on_push = true
  }
  encryption_configuration {
    encryption_type = "AES256"
  }
}

# Blob mounting (ECR, Jan 2026; free): a push of a layer that another repository of this registry already holds is a
# mount, not an upload. The five Spring images share their JRE base layers, so on a flaky uplink only the first image
# uploads them. Docker asks for the mount by itself; the pusher needs GetDownloadUrlForLayer on the source repository.
resource "aws_ecr_account_setting" "blob_mounting" {
  name  = "BLOB_MOUNTING"
  value = "ENABLED"
}

# Storage costs money ($0.10/GB-month): keep what is needed for rollbacks, expire the rest. ECR evaluates the rules
# by priority, and an image matched by a rule's tag filter is never expired by a lower-priority rule.
resource "aws_ecr_lifecycle_policy" "app" {
  for_each   = aws_ecr_repository.app
  repository = each.value.name
  policy = jsonencode({
    rules = [
      {
        rulePriority = 1
        description  = "Images promoted to prod (prod-<sha>, seatlock-lib ecrPromote): keep the last 5 as rollback targets"
        selection = {
          tagStatus     = "tagged"
          tagPrefixList = ["prod-"]
          countType     = "imageCountMoreThan"
          countNumber   = 5
        }
        action = { type = "expire" }
      },
      {
        rulePriority = 2
        description  = "Untagged images (a tag moved on, e.g. main-latest): gone after a day"
        selection = {
          tagStatus   = "untagged"
          countType   = "sinceImagePushed"
          countUnit   = "days"
          countNumber = 1
        }
        action = { type = "expire" }
      },
      {
        rulePriority = 3
        description  = "Everything else (main builds): keep the last 15"
        selection = {
          tagStatus   = "any"
          countType   = "imageCountMoreThan"
          countNumber = 15
        }
        action = { type = "expire" }
      },
    ]
  })
}

# ------------------------------------------------------------------------------------------------------------ CI
# Jenkins pushes with the keys of IAM user jenkins-ci (Jenkins credentials aws-access-key-id / aws-secret-access-key).
# Least privilege: push and tag to the seatlock/* repositories, nothing else (no delete, no other repositories).
data "aws_iam_user" "ci" {
  user_name = "jenkins-ci"
}

data "aws_iam_policy_document" "ci_push" {
  statement {
    sid       = "EcrToken"
    actions   = ["ecr:GetAuthorizationToken"]
    resources = ["*"]
  }
  statement {
    sid = "PushAndTagSeatlock"
    actions = [
      "ecr:BatchCheckLayerAvailability", "ecr:InitiateLayerUpload", "ecr:UploadLayerPart", "ecr:CompleteLayerUpload",
      "ecr:PutImage", "ecr:BatchGetImage", "ecr:DescribeImages",
      # blob mounting: reading a layer of a sibling repository to mount it
      "ecr:GetDownloadUrlForLayer",
    ]
    resources = [for r in aws_ecr_repository.app : r.arn]
  }
}

resource "aws_iam_policy" "ci_push" {
  name        = "seatlock-ci-ecr-push"
  description = "Jenkins (IAM user jenkins-ci): push images to seatlock/* and add the prod-<sha> tag; nothing else"
  policy      = data.aws_iam_policy_document.ci_push.json
}

resource "aws_iam_user_policy_attachment" "ci_push" {
  user       = data.aws_iam_user.ci.user_name
  policy_arn = aws_iam_policy.ci_push.arn
}

# ------------------------------------------------------------------------------------------------------------ budget
# The account is on the Free plan: usage is paid from credits. A budget counts credits as negative cost by default and
# would show $0 (never alert): include_credit = false makes it track what the resources really cost.
resource "aws_budgets_budget" "monthly" {
  name         = "seatlock-monthly"
  budget_type  = "COST"
  limit_amount = "20"
  limit_unit   = "USD"
  time_unit    = "MONTHLY"

  cost_types {
    include_credit = false
    include_refund = false
  }

  notification {
    comparison_operator        = "GREATER_THAN"
    threshold                  = 5
    threshold_type             = "ABSOLUTE_VALUE"
    notification_type          = "ACTUAL"
    subscriber_email_addresses = [var.budget_email]
  }

  notification {
    comparison_operator        = "GREATER_THAN"
    threshold                  = 10
    threshold_type             = "ABSOLUTE_VALUE"
    notification_type          = "ACTUAL"
    subscriber_email_addresses = [var.budget_email]
  }

  notification {
    comparison_operator        = "GREATER_THAN"
    threshold                  = 20
    threshold_type             = "ABSOLUTE_VALUE"
    notification_type          = "FORECASTED"
    subscriber_email_addresses = [var.budget_email]
  }
}
