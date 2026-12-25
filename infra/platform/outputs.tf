output "release" {
  value = var.release
}

output "office_address" {
  value = local.office_address
}

output "receipts_address" {
  value = local.receipts_address
}

output "office_bucket" {
  description = "For the page of the back office, see ci/release-office.sh"
  value       = module.office.bucket_name
}

output "autoscaling_group" {
  description = "For ci/await-rollout.sh, which waits until it runs the release"
  value       = module.api.autoscaling_group_name
}

output "target_group" {
  description = "For the containers of the local stack"
  value       = module.api.target_group_arn
}

output "operator_function" {
  value = module.operator.function_name
}

output "monitoring_instance" {
  value = module.monitoring.instance_id
}

output "schema_version" {
  value = module.operator.schema_version
}

output "api_environment" {
  description = "For the containers of the local stack"
  value       = module.api.environment
}
