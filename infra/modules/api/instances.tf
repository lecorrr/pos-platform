# The instances. Nothing on them is worth keeping: a new release, a new Amazon Linux or a failed health check replaces
# them one after the other.

locals {
  ports = { "requests" = 8080, "health and metrics" = 8081 }

  # The emulator has no instances that run anything. There, containers stand in for them.
  has_instances = length(var.stand_in_addresses) == 0

  # A new instance is slow until Java has compiled what is used often, see "A new instance is slow at first" in
  # docs/performance.md. So it gets its share of the requests little by little, and the old ones stay for as long.
  seconds_to_warm_up = 90

  # What the application is told. The local stack gives the same to its containers.
  environment = merge(var.environment, {
    AWS_REGION           = data.aws_region.current.region
    SPRING_CONFIG_IMPORT = "aws-secretsmanager:${var.secret.name}"
  })
}

data "aws_region" "current" {}

data "aws_ssm_parameter" "image" {
  name = "/aws/service/ami-amazon-linux-latest/al2023-ami-kernel-default-${var.architecture}"
}

resource "aws_security_group" "instances" {
  name        = "${var.name}-api"
  description = "The instances of the API"
  vpc_id      = var.vpc_id
}

resource "aws_vpc_security_group_ingress_rule" "from_load_balancer" {
  for_each = local.ports

  security_group_id            = aws_security_group.instances.id
  referenced_security_group_id = aws_security_group.load_balancer.id
  ip_protocol                  = "tcp"
  from_port                    = each.value
  to_port                      = each.value
  description                  = "Load balancer: ${each.key}"
}

resource "aws_vpc_security_group_egress_rule" "database" {
  security_group_id            = aws_security_group.instances.id
  referenced_security_group_id = var.database_security_group_id
  ip_protocol                  = "tcp"
  from_port                    = 5432
  to_port                      = 5432
  description                  = "PostgreSQL"
}

resource "aws_vpc_security_group_egress_rule" "https" {
  security_group_id = aws_security_group.instances.id
  cidr_ipv4         = "0.0.0.0/0"
  ip_protocol       = "tcp"
  from_port         = 443
  to_port           = 443
  description       = "The services of AWS, and the packages of Amazon Linux"
}

resource "aws_launch_template" "this" {
  name          = "${var.name}-api"
  image_id      = data.aws_ssm_parameter.image.insecure_value
  instance_type = var.instance_type

  update_default_version = true
  vpc_security_group_ids = [aws_security_group.instances.id]

  iam_instance_profile {
    arn = aws_iam_instance_profile.this.arn
  }

  # A request that somebody tricks the application into sending cannot get at the credentials of the instance: that
  # takes a token first, and the answer does not travel further than the instance itself.
  metadata_options {
    http_tokens                 = "required"
    http_put_response_hop_limit = 1
  }

  block_device_mappings {
    device_name = "/dev/xvda"

    ebs {
      volume_type = "gp3"
      volume_size = 20
      encrypted   = true
    }
  }

  user_data = base64encode(templatefile("${path.module}/start.sh.tftpl", {
    image       = var.image
    registry    = split("/", var.image)[0]
    region      = data.aws_region.current.region
    log_group   = aws_cloudwatch_log_group.this.name
    environment = local.environment
  }))

  tag_specifications {
    resource_type = "instance"
    # Prometheus finds the instances by their role. The password version is here so that new passwords change the
    # template and with it all instances: the application reads the password only when it starts.
    tags = {
      Name      = "${var.name}-api"
      Role      = "api"
      Release   = var.release
      Schema    = var.schema_version
      Passwords = var.password_version
    }
  }
}

resource "aws_autoscaling_group" "this" {
  name                = "${var.name}-api"
  min_size            = var.capacity.min
  max_size            = var.capacity.max
  vpc_zone_identifier = var.subnet_ids
  target_group_arns   = local.has_instances ? [aws_lb_target_group.this.arn] : []

  # An instance whose application does not answer is as useless as one that is off.
  health_check_type         = local.has_instances ? "ELB" : "EC2"
  health_check_grace_period = 180
  default_instance_warmup   = local.seconds_to_warm_up

  launch_template {
    id = aws_launch_template.this.id
    # A number and not $Latest, so that a rollback knows what was there before.
    version = aws_launch_template.this.latest_version
  }

  # A new launch template starts a rollout: new instances first, then the old ones go. If the alarm rings meanwhile,
  # everything goes back by itself.
  instance_refresh {
    strategy = "Rolling"

    preferences {
      min_healthy_percentage = 100
      max_healthy_percentage = 200
      auto_rollback          = true

      alarm_specification {
        alarms = [aws_cloudwatch_metric_alarm.errors.alarm_name]
      }
    }
  }

  enabled_metrics = local.has_instances ? ["GroupInServiceInstances", "GroupDesiredCapacity"] : []

  # The scaling policy and the schedule set it.
  lifecycle {
    ignore_changes = [desired_capacity]
  }

  depends_on = [aws_iam_role_policy.this, aws_lb_listener.this]
}

resource "aws_autoscaling_policy" "cpu" {
  name                   = "cpu"
  autoscaling_group_name = aws_autoscaling_group.this.name
  policy_type            = "TargetTrackingScaling"

  target_tracking_configuration {
    target_value = 50

    predefined_metric_specification {
      predefined_metric_type = "ASGAverageCPUUtilization"
    }
  }
}

# Nobody works with staging at night, so nothing runs then.
resource "aws_autoscaling_schedule" "working_hours" {
  for_each = var.working_hours == null ? {} : {
    start = { hour = var.working_hours.start, min = var.capacity.min, max = var.capacity.max }
    stop  = { hour = var.working_hours.stop, min = 0, max = 0 }
  }

  scheduled_action_name  = each.key
  autoscaling_group_name = aws_autoscaling_group.this.name
  recurrence             = "0 ${each.value.hour} * * MON-FRI"
  time_zone              = var.working_hours.time_zone
  min_size               = each.value.min
  max_size               = each.value.max
  desired_capacity       = each.value.min
}

resource "aws_cloudwatch_log_group" "this" {
  name              = "/pos/${var.name}/api"
  retention_in_days = var.log_days
}

# More than one request in fifty fails. It stops a rollout, and somebody is told, see the module alarms.
resource "aws_cloudwatch_metric_alarm" "errors" {
  alarm_name          = "${var.name}-api-errors"
  alarm_description   = "More than 2% of the requests fail. Runbook: The API answers with errors"
  comparison_operator = "GreaterThanThreshold"
  threshold           = 2
  evaluation_periods  = 3
  datapoints_to_alarm = 2
  treat_missing_data  = "notBreaching"
  alarm_actions       = var.alarm_topic_arns
  ok_actions          = var.alarm_topic_arns

  metric_query {
    id          = "percent"
    label       = "Failed requests in percent"
    return_data = true
    # A night with ten requests, one of them failed, wakes nobody.
    expression = "IF(requests > 50, 100 * (FILL(ours, 0) + FILL(balancer, 0)) / requests, 0)"
  }

  dynamic "metric_query" {
    for_each = {
      requests = "RequestCount"
      ours     = "HTTPCode_Target_5XX_Count"
      balancer = "HTTPCode_ELB_5XX_Count"
    }

    content {
      id = metric_query.key

      metric {
        namespace   = "AWS/ApplicationELB"
        metric_name = metric_query.value
        period      = 60
        stat        = "Sum"
        dimensions  = { LoadBalancer = aws_lb.this.arn_suffix }
      }
    }
  }
}
