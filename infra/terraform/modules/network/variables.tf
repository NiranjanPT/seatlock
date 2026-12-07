variable "name" {
  description = "Name prefix for the network's resources"
  type        = string
}

variable "region" {
  description = "AWS region (for the S3 endpoint's service name)"
  type        = string
}

variable "cidr" {
  description = "VPC address range; must not overlap k3s' 10.42.0.0/16 (pods) and 10.43.0.0/16 (services)"
  type        = string
  default     = "10.60.0.0/16"
}

variable "availability_zone" {
  description = "AZ of the one public subnet (m7i-flex.large is offered in 2a, 2b, 2c)"
  type        = string
}
