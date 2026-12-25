variable "account" {
  type        = string
  description = "The number of the AWS account. Terraform stops if it has the credentials of another one"
}

variable "repository" {
  type        = string
  description = "What Jenkins builds. Its own settings come from there too"
}

variable "pipeline_roles" {
  type        = list(string)
  description = "The roles that Jenkins takes on to deploy, one in each account, see infra/account"
}

variable "instance_type" {
  type        = string
  default     = "t4g.xlarge"
  description = "With Graviton, like the platform. The tests start databases and need about eight gigabytes"
}

variable "password_version" {
  type        = number
  default     = 1
  description = "Raise it for a new password. The instance is replaced then, and reads it when it starts"
}
