# The function that does what only the owner of the database may do: it migrates the schema, signs up merchants and
# cleans up after a restore. Every new release is migrated here before an instance of it starts.

terraform {
  required_providers {
    aws = { source = "hashicorp/aws" }
  }
}

resource "aws_security_group" "this" {
  name        = "${var.name}-operator"
  description = "The operator's function"
  vpc_id      = var.vpc_id
}

resource "aws_vpc_security_group_egress_rule" "database" {
  security_group_id            = aws_security_group.this.id
  referenced_security_group_id = var.database.security_group_id
  ip_protocol                  = "tcp"
  from_port                    = var.database.port
  to_port                      = var.database.port
  description                  = "PostgreSQL"
}

resource "aws_vpc_security_group_egress_rule" "aws" {
  security_group_id = aws_security_group.this.id
  cidr_ipv4         = "0.0.0.0/0"
  ip_protocol       = "tcp"
  from_port         = 443
  to_port           = 443
  description       = "Secrets Manager"
}

data "aws_iam_policy_document" "trust" {
  statement {
    actions = ["sts:AssumeRole"]

    principals {
      type        = "Service"
      identifiers = ["lambda.amazonaws.com"]
    }
  }
}

resource "aws_iam_role" "this" {
  name                 = "${var.name}-operator"
  assume_role_policy   = data.aws_iam_policy_document.trust.json
  permissions_boundary = var.permissions_boundary
}

data "aws_iam_policy_document" "this" {
  statement {
    sid       = "ReadBothPasswords"
    actions   = ["secretsmanager:GetSecretValue"]
    resources = [var.database.owner_secret_arn, var.database.app_secret_arn]
  }

  statement {
    sid       = "WriteItsLog"
    actions   = ["logs:CreateLogStream", "logs:PutLogEvents"]
    resources = ["${aws_cloudwatch_log_group.this.arn}:*"]
  }

  # Lambda connects a function to a network with these. They cannot be limited to one network.
  statement {
    sid = "JoinTheNetwork"
    actions = [
      "ec2:AssignPrivateIpAddresses",
      "ec2:CreateNetworkInterface",
      "ec2:DeleteNetworkInterface",
      "ec2:DescribeNetworkInterfaces",
      "ec2:DescribeSubnets",
      "ec2:UnassignPrivateIpAddresses",
    ]
    resources = ["*"]
  }
}

resource "aws_iam_role_policy" "this" {
  name   = "operator"
  role   = aws_iam_role.this.id
  policy = data.aws_iam_policy_document.this.json
}

resource "aws_cloudwatch_log_group" "this" {
  name              = "/aws/lambda/${var.name}-operator"
  retention_in_days = 90
}

resource "aws_lambda_function" "this" {
  function_name = "${var.name}-operator"
  description   = "Migrates the database, signs up merchants, cleans up after a restore"
  role          = aws_iam_role.this.arn

  runtime       = "java21"
  handler       = "platform.pos.functions.operator.OperatorHandler"
  architectures = [var.architecture]
  s3_bucket     = var.code.bucket
  s3_key        = "${var.code.prefix}/operator.zip"

  memory_size = 1024
  # A migration of a large table takes its time.
  timeout = 900

  vpc_config {
    subnet_ids         = var.subnet_ids
    security_group_ids = [aws_security_group.this.id]
  }

  environment {
    variables = {
      DB_URL       = var.database.url
      DB_OWNER     = var.database.owner
      OWNER_SECRET = var.database.owner_secret_arn
      APP_SECRET   = var.database.app_secret_arn
    }
  }

  logging_config {
    log_format = "JSON"
    log_group  = aws_cloudwatch_log_group.this.name
  }

  depends_on = [
    aws_iam_role_policy.this,
    aws_vpc_security_group_egress_rule.aws,
    aws_vpc_security_group_egress_rule.database,
  ]
}

# Terraform waits for the answer, and a migration that fails stops the run before anything else changes.
resource "aws_lambda_invocation" "migrate" {
  function_name = aws_lambda_function.this.function_name
  input         = jsonencode({ action = "migrate" })

  triggers = {
    release          = var.release
    password_version = var.password_version
    database         = var.database.url
  }
}
