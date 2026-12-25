output "name_servers" {
  description = "For the registrar of the domain"
  value       = aws_route53_zone.this.name_servers
}
