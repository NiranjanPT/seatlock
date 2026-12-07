output "vpc_id" {
  value = aws_vpc.this.id
}

output "public_subnet_id" {
  value = aws_subnet.public.id
}

output "s3_prefix_list_cidrs" {
  description = "S3's address ranges in this region (sorted), for catalog-service's NetworkPolicy egress"
  value       = sort([for e in data.aws_ec2_managed_prefix_list.s3.entries : e.cidr])
}
