# Who can reach the API, and how a release gets there. AWS's answers are made up, so no account is needed.

mock_provider "aws" {
  mock_data "aws_region" {
    defaults = { region = "us-east-1" }
  }

  mock_data "aws_iam_policy_document" {
    defaults = { json = "{}" }
  }

  mock_data "aws_caller_identity" {
    defaults = { account_id = "333333333333" }
  }
}

variables {
  name                       = "pos-test"
  release                    = "1.0.0-test"
  schema_version             = "8"
  password_version           = 1
  image                      = "333333333333.dkr.ecr.us-east-1.amazonaws.com/pos-api:1.0.0-test"
  repository_arn             = "arn:aws:ecr:us-east-1:333333333333:repository/pos-api"
  architecture               = "arm64"
  instance_type              = "t4g.small"
  capacity                   = { min = 2, max = 6 }
  permissions_boundary       = "arn:aws:iam::333333333333:policy/pos-boundary"
  vpc_id                     = "vpc-1"
  subnet_ids                 = ["subnet-1", "subnet-2"]
  certificate_arn            = "arn:aws:acm:us-east-1:333333333333:certificate/1"
  database_security_group_id = "sg-1"
  secret                     = { name = "pos-test/database-app", arn = "arn:aws:secretsmanager:us-east-1:333333333333:secret:pos-test" }
  receipts_queue_arn         = "arn:aws:sqs:us-east-1:333333333333:pos-test-receipts"
  settlements                = { bucket_arn = "arn:aws:s3:::pos-test", queue_arn = "arn:aws:sqs:us-east-1:333333333333:pos-test-settlements" }
  environment                = { POS_DB_URL = "jdbc:postgresql://database:5432/pos" }
  log_days                   = 90
  alarm_topic_arns           = []
  is_protected               = true
}

run "on_aws" {
  command = plan

  assert {
    condition     = aws_lb.this.internal
    error_message = "The load balancer has no address on the internet. CloudFront is the only way in."
  }

  assert {
    condition     = aws_lb.this.idle_timeout > 60
    error_message = "CloudFront lets go of a connection first, after 60 seconds."
  }

  assert {
    condition     = aws_lb_listener.this.protocol == "HTTPS" && aws_lb_listener.this.port == 443
    error_message = "Between CloudFront and the load balancer there is TLS as well."
  }

  assert {
    condition     = aws_vpc_security_group_ingress_rule.cloudfront.prefix_list_id == data.aws_ec2_managed_prefix_list.cloudfront.id
    error_message = "Only CloudFront's addresses may knock."
  }

  assert {
    condition     = aws_launch_template.this.metadata_options[0].http_tokens == "required"
    error_message = "The credentials of an instance take a token first, so a forged request does not get them."
  }

  assert {
    condition     = one(one(aws_autoscaling_group.this.instance_refresh).preferences).auto_rollback && one(one(aws_autoscaling_group.this.instance_refresh).preferences).min_healthy_percentage == 100
    error_message = "A release never takes away capacity, and goes back by itself when requests fail."
  }

  assert {
    condition     = aws_lb_target_group.this.slow_start > 0 && aws_autoscaling_group.this.default_instance_warmup >= aws_lb_target_group.this.slow_start
    error_message = "The old instances stay until the new ones are at full speed."
  }

  assert {
    condition     = strcontains(base64decode(aws_launch_template.this.user_data), var.image)
    error_message = "The instances run this release."
  }

  assert {
    condition     = !strcontains(lower(jsonencode(output.environment)), "password")
    error_message = "What the application is told is in the state and in the launch template, so there is no password in it."
  }
}

run "after_a_change_of_the_passwords" {
  command = plan

  variables {
    password_version = 2
  }

  assert {
    condition     = aws_launch_template.this.tag_specifications[0].tags["Passwords"] == "2"
    error_message = "The template changes, so all instances are replaced. The old ones would be locked out."
  }
}

run "in_the_emulator" {
  command = plan

  variables {
    certificate_arn = null
    stand_ins       = ["api-1", "api-2"]
  }

  assert {
    condition     = length(aws_lb_target_group_attachment.stand_in) == 2 && length(aws_autoscaling_group.this.target_group_arns) == 0
    error_message = "Two containers stand in for the instances, and the group does not add any of its own."
  }
}
