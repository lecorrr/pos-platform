terraform {
  required_version = ">= 1.11"

  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = "6.75.0"
    }
  }

  # The bucket comes from the command line, see ci/terraform.sh.
  backend "s3" {
    key          = "account.tfstate"
    region       = "us-east-1"
    encrypt      = true
    use_lockfile = true
  }
}

provider "aws" {
  region              = "us-east-1"
  allowed_account_ids = [var.account]
  s3_use_path_style   = var.is_emulator

  default_tags {
    tags = {
      Project   = "pos"
      ManagedBy = "terraform"
    }
  }
}
