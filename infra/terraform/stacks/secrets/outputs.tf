output "parameters" {
  description = "Parameter names and their value versions (never values)"
  value       = { for k, p in aws_ssm_parameter.secret : p.name => p.value_wo_version }
}
