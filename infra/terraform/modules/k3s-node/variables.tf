variable "name" {
  description = "Name prefix"
  type        = string
}

variable "region" {
  type = string
}

variable "vpc_id" {
  type = string
}

variable "subnet_id" {
  type = string
}

variable "operator_cidr" {
  description = "The operator's public IP as a /32: SSH, the k3s API and (unless public_web) HTTPS"
  type        = string
}

variable "public_web" {
  description = "true = HTTPS (443) open to everyone, for a demo; false = the operator's IP only"
  type        = bool
}

variable "ssh_public_key" {
  description = "OpenSSH public key of the operator's dedicated key (~/.ssh/seatlock-aws_ed25519.pub)"
  type        = string
}

variable "ami_id" {
  description = "Pinned AMI id: a new AMI must never replace the instance by surprise"
  type        = string
}

variable "instance_type" {
  type = string
}

variable "root_volume_gb" {
  type = number
}

variable "running" {
  description = "Desired state: true = running, false = stopped (EBS and EIP kept)"
  type        = bool
}

variable "posters_bucket_arn" {
  type = string
}
