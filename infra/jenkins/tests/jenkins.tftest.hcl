# Jenkins can deploy, and that is all it can do in other accounts:
#
#   terraform test -var-file=environments/tools.tfvars
#
# AWS's answers are made up, so no account is needed.

mock_provider "aws" {
  mock_data "aws_iam_policy_document" {
    defaults = { json = "{}" }
  }
}

run "the_machine_has_a_role_and_no_door" {
  command = apply

  assert {
    condition = toset(flatten([
      for statement in data.aws_iam_policy_document.this.statement : statement.resources
      if contains(statement.actions, "sts:AssumeRole")
    ])) == toset(var.pipeline_roles)
    error_message = "It takes on the role of the pipeline and no other one."
  }

  assert {
    condition = alltrue([
      for statement in data.aws_iam_policy_document.this.statement : !contains(statement.resources, "*")
    ])
    error_message = "Every right is about something certain."
  }

  assert {
    condition     = length(aws_security_group.this.ingress) == 0
    error_message = "Nothing may connect."
  }

  assert {
    condition     = aws_instance.this.metadata_options[0].http_tokens == "required"
    error_message = "Its credentials cannot be had by a request that somebody has made it send."
  }

  assert {
    condition     = aws_ebs_volume.data.encrypted && aws_instance.this.root_block_device[0].encrypted
    error_message = "Its disks are encrypted."
  }
}
