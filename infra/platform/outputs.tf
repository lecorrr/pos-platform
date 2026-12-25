output "release" {
  value = var.release
}

output "receipts_address" {
  value = local.receipts_address
}

output "operator_function" {
  value = module.operator.function_name
}

output "schema_version" {
  value = module.operator.schema_version
}
