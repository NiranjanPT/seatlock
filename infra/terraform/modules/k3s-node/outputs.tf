output "instance_id" {
  value = aws_instance.node.id
}

output "instance_arn" {
  value = aws_instance.node.arn
}

output "public_ip" {
  value = aws_eip.this.public_ip
}

output "host" {
  value = local.host
}

output "security_group_id" {
  value = aws_security_group.node.id
}

output "role_name" {
  value = aws_iam_role.node.name
}
