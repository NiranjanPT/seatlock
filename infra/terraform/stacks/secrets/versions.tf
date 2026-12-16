terraform {
  # Write-only arguments (value_wo) and ephemeral variables need Terraform >= 1.11
  required_version = "~> 1.17"
  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = "~> 6.75"
    }
  }
  # Its own state: start/stop/myip plan the prod stack many times a day and must never need (or see) a secret value
  backend "s3" {
    bucket       = "seatlock-tfstate-969788248493"
    key          = "secrets/terraform.tfstate"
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
      Stack     = "secrets"
      ManagedBy = "terraform"
    }
  }
}
