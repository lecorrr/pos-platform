output "function_name" {
  value = aws_lambda_function.this.function_name
}

output "security_group_id" {
  value = aws_security_group.this.id
}

output "schema_version" {
  description = "Known once the migration is through. Whoever uses it waits for that"
  value       = jsondecode(aws_lambda_invocation.migrate.result)["schemaVersion"]
}
