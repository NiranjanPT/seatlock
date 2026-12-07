output "instance_id" {
  value = module.node.instance_id
}

output "public_ip" {
  value = module.node.public_ip
}

output "host" {
  value = module.node.host
}

output "public_url" {
  description = "values-aws.yaml publicUrl must be exactly this (scripts/aws.sh status checks it)"
  value       = "https://${module.node.host}"
}

output "ssh" {
  value = "ssh -i ~/.ssh/seatlock-aws_ed25519 ubuntu@${module.node.public_ip}"
}

output "kubeconfig_hint" {
  value = "make aws-kubeconfig  ->  KUBECONFIG=~/.kube/seatlock-aws kubectl get nodes"
}

output "posters_bucket" {
  value = aws_s3_bucket.posters.bucket
}

output "s3_prefix_list_cidrs" {
  description = "values-aws.yaml networkPolicy.catalogExtraEgress must allow exactly these on 443"
  value       = module.network.s3_prefix_list_cidrs
}

output "security_group_id" {
  value = module.node.security_group_id
}

output "auto_stop" {
  value = {
    schedule = module.auto_stop.schedule_name
    alarm    = module.auto_stop.alarm_name
  }
}
