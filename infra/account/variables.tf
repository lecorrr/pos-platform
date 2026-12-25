variable "account" {
  type        = string
  description = "The number of the AWS account. Terraform stops if it has the credentials of another one"
}

variable "zone" {
  type        = string
  description = "The domain, or the part of it, that this account looks after"
}

variable "delegated_zones" {
  type        = map(list(string))
  default     = {}
  description = "Parts of the domain that other accounts look after, each with the four name servers of its zone"
}

variable "pipeline_principals" {
  type        = list(string)
  description = "Who may deploy: the role that Jenkins has on its instance"
}

variable "monthly_budget_dollars" {
  type    = number
  default = 250
}

variable "budget_email" {
  type    = string
  default = null
}

variable "is_emulator" {
  type    = bool
  default = false
}
