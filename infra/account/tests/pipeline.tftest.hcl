# The pipeline must not be able to give itself more than it has:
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

  mock_resource "aws_iam_policy" {
    defaults = { arn = "arn:aws:iam::333333333333:policy/pos-boundary" }
  }
}

run "the_pipeline_stays_within_its_limits" {
  command = apply

  assert {
    condition = alltrue([
      for statement in data.aws_iam_policy_document.roles.statement :
      contains(statement.condition[*].variable, "iam:PermissionsBoundary")
      if contains(statement.actions, "iam:CreateRole") || contains(statement.actions, "iam:PutRolePolicy")
    ])
    error_message = "Whatever role it makes or changes has the boundary."
  }

  assert {
    condition = !anytrue([
      for statement in concat(data.aws_iam_policy_document.roles.statement, data.aws_iam_policy_document.build.statement) :
      length(setintersection(statement.actions, ["*", "iam:*", "iam:CreatePolicyVersion", "iam:DeleteRolePermissionsBoundary", "iam:CreateUser"])) > 0
      if statement.effect != "Deny"
    ])
    error_message = "It can neither widen the boundary nor take it off a role."
  }

  assert {
    condition = anytrue([
      for statement in data.aws_iam_policy_document.roles.statement :
      statement.effect == "Deny" && contains(statement.resources, "arn:aws:iam::333333333333:role/pos-pipeline")
    ])
    error_message = "Its own role is out of its reach."
  }

  assert {
    condition     = aws_ecr_repository.api.image_tag_mutability == "IMMUTABLE"
    error_message = "A release that is there stays what it is."
  }
}
