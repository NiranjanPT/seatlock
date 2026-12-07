output "ecr_repositories" {
  value = sort([for r in aws_ecr_repository.app : r.repository_url])
}

output "ci_policy_arn" {
  value = aws_iam_policy.ci_push.arn
}

output "budget_name" {
  value = aws_budgets_budget.monthly.name
}
