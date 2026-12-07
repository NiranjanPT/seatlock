# A small VPC of its own: one public subnet, an internet gateway, no NAT gateway (the single instance has a public
# Elastic IP and needs no private subnet). Same price as the default VPC ($0), but everything about it is in code and
# nothing else in the account shares it.

resource "aws_vpc" "this" {
  # 10.60/16: no overlap with k3s' own pod (10.42/16) and service (10.43/16) networks
  cidr_block           = var.cidr
  enable_dns_support   = true
  enable_dns_hostnames = true
  tags                 = { Name = var.name }
}

# The VPC's default security group, emptied: nothing can use it by accident (CIS AWS 5.4)
resource "aws_default_security_group" "this" {
  vpc_id = aws_vpc.this.id
  tags   = { Name = "${var.name}-default-unused" }
}

resource "aws_internet_gateway" "this" {
  vpc_id = aws_vpc.this.id
  tags   = { Name = var.name }
}

resource "aws_subnet" "public" {
  vpc_id            = aws_vpc.this.id
  cidr_block        = cidrsubnet(var.cidr, 8, 1)
  availability_zone = var.availability_zone
  # The instance gets an Elastic IP; nothing gets an automatic public address
  map_public_ip_on_launch = false
  tags                    = { Name = "${var.name}-public" }
}

resource "aws_route_table" "public" {
  vpc_id = aws_vpc.this.id
  route {
    cidr_block = "0.0.0.0/0"
    gateway_id = aws_internet_gateway.this.id
  }
  tags = { Name = "${var.name}-public" }
}

resource "aws_route_table_association" "public" {
  subnet_id      = aws_subnet.public.id
  route_table_id = aws_route_table.public.id
}

# S3 gateway endpoint: free, and the instance's S3 traffic (catalog-service's HEAD/COPY/DELETE of posters) stays on
# the AWS network instead of going out through the internet gateway
resource "aws_vpc_endpoint" "s3" {
  vpc_id            = aws_vpc.this.id
  service_name      = "com.amazonaws.${var.region}.s3"
  vpc_endpoint_type = "Gateway"
  route_table_ids   = [aws_route_table.public.id]
  tags              = { Name = "${var.name}-s3" }
}

# The address ranges S3 uses in this region: the NetworkPolicy for catalog-service allows egress to these only
data "aws_ec2_managed_prefix_list" "s3" {
  name = "com.amazonaws.${var.region}.s3"
}
