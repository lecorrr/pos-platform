# The load balancer has no address on the internet. CloudFront comes to it from inside the network, through its VPC
# origin, and nobody can go around CloudFront and its firewall.

data "aws_ec2_managed_prefix_list" "cloudfront" {
  name = "com.amazonaws.global.cloudfront.origin-facing"
}

locals {
  listener_port = var.certificate_arn == null ? 80 : 443
}

resource "aws_security_group" "load_balancer" {
  name        = "${var.name}-load-balancer"
  description = "The load balancer, open to CloudFront only"
  vpc_id      = var.vpc_id
}

resource "aws_vpc_security_group_ingress_rule" "cloudfront" {
  security_group_id = aws_security_group.load_balancer.id
  prefix_list_id    = data.aws_ec2_managed_prefix_list.cloudfront.id
  ip_protocol       = "tcp"
  from_port         = local.listener_port
  to_port           = local.listener_port
  description       = "CloudFront"
}

resource "aws_vpc_security_group_egress_rule" "to_instances" {
  for_each = local.ports

  security_group_id            = aws_security_group.load_balancer.id
  referenced_security_group_id = aws_security_group.instances.id
  ip_protocol                  = "tcp"
  from_port                    = each.value
  to_port                      = each.value
  description                  = each.key
}

resource "aws_lb" "this" {
  name               = var.name
  internal           = true
  load_balancer_type = "application"
  subnets            = var.subnet_ids
  security_groups    = [aws_security_group.load_balancer.id]

  # The API trusts the last addresses in X-Forwarded-For, see ClientNetwork.
  xff_header_processing_mode = "append"
  drop_invalid_header_fields = true
  enable_deletion_protection = var.is_protected
}

resource "aws_lb_target_group" "this" {
  # The name changes with the type, because a group cannot change its type while a listener uses it.
  name        = local.has_instances ? var.name : "${var.name}-ip"
  target_type = local.has_instances ? "instance" : "ip"
  port        = local.ports["requests"]
  protocol    = "HTTP"
  vpc_id      = var.vpc_id

  # The API gets 20 seconds to finish its requests when it stops, so no new ones may come after that.
  deregistration_delay = 20
  slow_start           = local.seconds_to_warm_up

  health_check {
    port                = local.ports["health and metrics"]
    path                = "/actuator/health/readiness"
    interval            = 10
    timeout             = 5
    healthy_threshold   = 2
    unhealthy_threshold = 3
  }

  lifecycle {
    create_before_destroy = true
  }
}

resource "aws_lb_target_group_attachment" "stand_in" {
  for_each = toset(var.stand_in_addresses)

  target_group_arn  = aws_lb_target_group.this.arn
  target_id         = each.value
  port              = local.ports["requests"]
  availability_zone = "all"
}

resource "aws_lb_listener" "this" {
  load_balancer_arn = aws_lb.this.arn
  port              = local.listener_port
  protocol          = var.certificate_arn == null ? "HTTP" : "HTTPS"
  certificate_arn   = var.certificate_arn
  ssl_policy        = var.certificate_arn == null ? null : "ELBSecurityPolicy-TLS13-1-2-2021-06"

  default_action {
    type             = "forward"
    target_group_arn = aws_lb_target_group.this.arn
  }
}
