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

  # Whoever sends the next request has to let go of a connection first. Otherwise a request gets lost in one that is
  # just being closed. CloudFront does after 60 seconds, and the API only after 75, see keep-alive-timeout.
  idle_timeout = 65

  # The API trusts the last addresses in X-Forwarded-For, see ClientNetwork.
  xff_header_processing_mode = "append"
  drop_invalid_header_fields = true
  enable_deletion_protection = var.is_protected
}

resource "aws_lb_target_group" "this" {
  name     = var.name
  port     = local.ports["requests"]
  protocol = "HTTP"
  vpc_id   = var.vpc_id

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
}

# The emulator takes the name of a container where AWS wants the id of an instance.
resource "aws_lb_target_group_attachment" "stand_in" {
  for_each = toset(var.stand_ins)

  target_group_arn = aws_lb_target_group.this.arn
  target_id        = each.value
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
