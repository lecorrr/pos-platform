output "identifier" {
  value = aws_db_instance.this.identifier
}

output "address" {
  value = aws_db_instance.this.address

  # Whoever knows the address may also connect.
  depends_on = [aws_vpc_security_group_ingress_rule.clients]
}

output "port" {
  value = aws_db_instance.this.port
}

output "owner" {
  value = aws_db_instance.this.username
}

output "security_group_id" {
  value = aws_security_group.this.id
}

# From the versions and not the secrets, so that whoever uses them waits until there is something inside.
output "owner_secret_arn" {
  value = aws_secretsmanager_secret_version.owner.secret_id
}

output "app_secret_arn" {
  value = aws_secretsmanager_secret_version.app.secret_id
}

output "app_secret_name" {
  value = aws_secretsmanager_secret.app.name
}
