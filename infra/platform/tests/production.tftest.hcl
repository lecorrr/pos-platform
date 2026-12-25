# What production must have, whatever else changes, with its real settings:
#
#   terraform test -var-file=environments/prod.tfvars
#
# AWS's answers are made up, so no account is needed.

mock_provider "aws" {
  mock_data "aws_caller_identity" {
    defaults = { account_id = "333333333333" }
  }

  mock_data "aws_iam_policy_document" {
    defaults = { json = "{}" }
  }

  mock_data "aws_iam_policy" {
    defaults = { arn = "arn:aws:iam::333333333333:policy/pos-boundary" }
  }

  mock_data "aws_ecr_repository" {
    defaults = {
      arn            = "arn:aws:ecr:us-east-1:333333333333:repository/pos-api"
      repository_url = "333333333333.dkr.ecr.us-east-1.amazonaws.com/pos-api"
    }
  }

  mock_data "aws_availability_zones" {
    defaults = { names = ["us-east-1a", "us-east-1b", "us-east-1c"] }
  }

  mock_data "aws_region" {
    defaults = { region = "us-east-1" }
  }

  mock_ephemeral "aws_secretsmanager_secret_version" {
    defaults = { secret_string = "{\"POS_OWNER_PASSWORD\": \"made-up\"}" }
  }
}

variables {
  release = "1.0.0-test"
}

run "production" {
  command = plan

  assert {
    condition     = var.capacity.min >= 2 && var.database.multi_az && var.is_protected
    error_message = "Two instances, and a database with a standby that nobody can delete."
  }

  assert {
    condition     = var.emulator == null && var.working_hours == null
    error_message = "Production is real, and it has no closing time."
  }

  assert {
    condition     = output.office_address == "https://pos.example.com" && output.receipts_address == "https://receipts.pos.example.com"
    error_message = "Receipts are on a host of their own: they show what merchants typed."
  }

  assert {
    # All but the address of the database, which nobody knows before there is one.
    condition = { for name, value in output.api_environment : name => value if name != "POS_DB_URL" } == {
      AWS_REGION             = "us-east-1"
      POS_RECEIPTS_ADDRESS   = "https://receipts.pos.example.com"
      POS_RECEIPTS_QUEUE     = "pos-prod-receipts"
      POS_SECURE_COOKIES     = "true"
      POS_SETTLEMENTS_BUCKET = "pos-prod-333333333333-settlements"
      POS_SETTLEMENTS_QUEUE  = "pos-prod-settlements"
      SPRING_CONFIG_IMPORT   = "aws-secretsmanager:pos-prod/database-app"
    }
    error_message = "The instances are told this and nothing else."
  }
}

run "refuses_a_release_that_is_no_tag" {
  command = plan

  variables {
    release = "latest version"
  }

  expect_failures = [var.release]
}
