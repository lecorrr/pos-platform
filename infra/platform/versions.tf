terraform {
  # 1.11 for write-only arguments, which keep the passwords of the database out of the state.
  required_version = ">= 1.11"

  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = "6.75.0"
    }
  }

  # The bucket comes from the command line, see ci/terraform.sh: every account has its own. S3 itself locks the state.
  backend "s3" {
    key          = "platform.tfstate"
    region       = "us-east-1"
    encrypt      = true
    use_lockfile = true
  }
}

# One region for everything. The shops are in the United States, and the certificates of CloudFront and the numbers of
# the check from outside exist only in us-east-1.
provider "aws" {
  region              = "us-east-1"
  allowed_account_ids = [var.account]
  s3_use_path_style   = var.emulator != null

  default_tags {
    tags = {
      Project     = "pos"
      Environment = var.environment
      ManagedBy   = "terraform"
    }
  }
}
