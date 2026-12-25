# The role of the pipeline. It may build the platform and nothing else, and it cannot give itself more: every role it
# makes has the boundary below, and the boundary, this role and other people's roles are out of its reach.

data "aws_iam_policy_document" "pipeline_trust" {
  statement {
    actions = ["sts:AssumeRole"]

    principals {
      type        = "AWS"
      identifiers = var.pipeline_principals
    }
  }
}

resource "aws_iam_role" "pipeline" {
  name                 = "pos-pipeline"
  description          = "Jenkins, when it deploys to this account"
  assume_role_policy   = data.aws_iam_policy_document.pipeline_trust.json
  max_session_duration = 2 * 60 * 60
}

data "aws_iam_policy_document" "boundary" {
  statement {
    sid = "WhatTheRolesOfThePlatformNeedAtMost"
    actions = [
      "ec2:AssignPrivateIpAddresses",
      "ec2:CreateNetworkInterface",
      "ec2:DeleteNetworkInterface",
      "ec2:DescribeInstances",
      "ec2:DescribeNetworkInterfaces",
      "ec2:DescribeSubnets",
      "ec2:UnassignPrivateIpAddresses",
      "ec2messages:*",
      "ecr:BatchCheckLayerAvailability",
      "ecr:BatchGetImage",
      "ecr:GetAuthorizationToken",
      "ecr:GetDownloadUrlForLayer",
      "logs:CreateLogStream",
      "logs:PutLogEvents",
      "rds:StartDBInstance",
      "rds:StopDBInstance",
      "s3:GetObject",
      "s3:ListBucket",
      "s3:PutObject",
      "secretsmanager:GetSecretValue",
      "sns:Publish",
      "sqs:*",
      "ssm:UpdateInstanceInformation",
      "ssmmessages:*",
    ]
    resources = ["*"]
  }

  statement {
    sid           = "OnlySecretsOfThePlatform"
    effect        = "Deny"
    actions       = ["secretsmanager:GetSecretValue"]
    not_resources = ["arn:aws:secretsmanager:*:${local.account}:secret:pos-*"]
  }
}

resource "aws_iam_policy" "boundary" {
  name        = "pos-boundary"
  description = "The most that a role of the platform can do, whatever its own policies say"
  policy      = data.aws_iam_policy_document.boundary.json
}

data "aws_iam_policy_document" "build" {
  statement {
    sid = "BuildThePlatform"
    actions = [
      "acm:*",
      "autoscaling:*",
      "cloudfront:*",
      "cloudwatch:*",
      "ec2:*",
      "elasticloadbalancing:*",
      "lambda:*",
      "logs:*",
      "rds:*",
      "route53:*",
      "scheduler:*",
      "sns:*",
      "sqs:*",
      "ssm:GetParameter",
      "ssm:GetParameters",
      "wafv2:*",
    ]
    resources = ["*"]
  }

  statement {
    sid       = "ItsBuckets"
    actions   = ["s3:*"]
    resources = ["arn:aws:s3:::pos-*", "arn:aws:s3:::pos-*/*"]
  }

  statement {
    sid       = "ItsSecrets"
    actions   = ["secretsmanager:*"]
    resources = ["arn:aws:secretsmanager:*:${local.account}:secret:pos-*"]
  }

  statement {
    sid       = "RandomPasswords"
    actions   = ["secretsmanager:GetRandomPassword"]
    resources = ["*"]
  }

  statement {
    sid       = "PushImages"
    actions   = ["ecr:*"]
    resources = [aws_ecr_repository.api.arn]
  }

  statement {
    sid       = "FindTheRegistry"
    actions   = ["ecr:DescribeRepositories", "ecr:GetAuthorizationToken", "ecr:ListTagsForResource"]
    resources = ["*"]
  }
}

data "aws_iam_policy_document" "roles" {
  statement {
    sid = "LookAtRoles"
    actions = [
      "iam:GetInstanceProfile",
      "iam:GetPolicy",
      "iam:GetPolicyVersion",
      "iam:GetRole",
      "iam:GetRolePolicy",
      "iam:ListAttachedRolePolicies",
      "iam:ListInstanceProfilesForRole",
      "iam:ListPolicies",
      "iam:ListPolicyTags",
      "iam:ListPolicyVersions",
      "iam:ListRolePolicies",
      "iam:ListRoleTags",
    ]
    resources = ["*"]
  }

  # Without the boundary these are refused.
  statement {
    sid = "MakeRolesWithinTheBoundary"
    actions = [
      "iam:AttachRolePolicy",
      "iam:CreateRole",
      "iam:DeleteRolePolicy",
      "iam:DetachRolePolicy",
      "iam:PutRolePermissionsBoundary",
      "iam:PutRolePolicy",
    ]
    resources = ["arn:aws:iam::${local.account}:role/pos-*"]

    condition {
      test     = "StringEquals"
      variable = "iam:PermissionsBoundary"
      values   = [aws_iam_policy.boundary.arn]
    }
  }

  statement {
    sid = "LookAfterItsRoles"
    actions = [
      "iam:AddRoleToInstanceProfile",
      "iam:CreateInstanceProfile",
      "iam:DeleteInstanceProfile",
      "iam:DeleteRole",
      "iam:RemoveRoleFromInstanceProfile",
      "iam:TagInstanceProfile",
      "iam:TagRole",
      "iam:UntagInstanceProfile",
      "iam:UntagRole",
      "iam:UpdateAssumeRolePolicy",
      "iam:UpdateRole",
    ]
    resources = [
      "arn:aws:iam::${local.account}:role/pos-*",
      "arn:aws:iam::${local.account}:instance-profile/pos-*",
    ]
  }

  # The emulator does not know that these calls are about one instance profile. AWS does.
  dynamic "statement" {
    for_each = var.is_emulator ? [1] : []

    content {
      actions   = ["iam:CreateInstanceProfile", "iam:DeleteInstanceProfile", "iam:TagInstanceProfile"]
      resources = ["*"]
    }
  }

  statement {
    sid       = "GiveRolesToServices"
    actions   = ["iam:PassRole"]
    resources = ["arn:aws:iam::${local.account}:role/pos-*"]

    condition {
      test     = "StringEquals"
      variable = "iam:PassedToService"
      values   = ["ec2.amazonaws.com", "lambda.amazonaws.com", "scheduler.amazonaws.com"]
    }
  }

  # AWS makes these by itself when a service is used for the first time.
  statement {
    sid       = "RolesOfServices"
    actions   = ["iam:CreateServiceLinkedRole"]
    resources = ["arn:aws:iam::${local.account}:role/aws-service-role/*"]
  }

  # Its own role is called pos-something too.
  statement {
    sid       = "NotItself"
    effect    = "Deny"
    actions   = ["iam:Attach*", "iam:Create*", "iam:Delete*", "iam:Detach*", "iam:PassRole", "iam:Put*", "iam:Update*"]
    resources = ["arn:aws:iam::${local.account}:role/pos-pipeline"]
  }

  statement {
    sid       = "NotTheState"
    effect    = "Deny"
    actions   = ["s3:DeleteBucket", "s3:PutBucketPolicy", "s3:PutBucketVersioning", "s3:PutLifecycleConfiguration"]
    resources = ["arn:aws:s3:::pos-${local.account}-state", aws_s3_bucket.releases.arn]
  }
}

resource "aws_iam_role_policy" "build" {
  name   = "build"
  role   = aws_iam_role.pipeline.id
  policy = data.aws_iam_policy_document.build.json
}

resource "aws_iam_role_policy" "roles" {
  name   = "roles"
  role   = aws_iam_role.pipeline.id
  policy = data.aws_iam_policy_document.roles.json
}
