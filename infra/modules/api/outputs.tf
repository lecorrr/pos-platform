output "load_balancer" {
  value = {
    arn        = aws_lb.this.arn
    arn_suffix = aws_lb.this.arn_suffix
    dns_name   = aws_lb.this.dns_name
  }

  # CloudFront's way in is of no use before there is a listener.
  depends_on = [aws_lb_listener.this]
}

output "target_group_arn" {
  value = aws_lb_target_group.this.arn
}

output "autoscaling_group_name" {
  value = aws_autoscaling_group.this.name
}

output "security_group_id" {
  value = aws_security_group.instances.id
}

output "environment" {
  description = "For the containers of the local stack, which run what the instances would run"
  value       = local.environment
}
