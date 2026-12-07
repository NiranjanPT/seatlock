terraform {
  required_version = "~> 1.17"
  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = "~> 6.75"
    }
  }
  # State in S3 (bucket bootstrapped once by hand: ../../README.md), never in git. use_lockfile = S3's native lock
  # file (no DynamoDB table); the bucket is versioned, so an older state can always be recovered.
  backend "s3" {
    bucket       = "seatlock-tfstate-969788248493"
    key          = "shared/terraform.tfstate"
    region       = "ap-southeast-2"
    use_lockfile = true
    encrypt      = true
  }
}

provider "aws" {
  region = var.region
  # A wrong profile or key can never touch another account
  allowed_account_ids = ["969788248493"]
  default_tags {
    tags = {
      Project   = "seatlock"
      Stack     = "shared"
      ManagedBy = "terraform"
    }
  }
}
