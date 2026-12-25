variable "account" {
  type        = string
  description = "The number of the AWS account. Terraform stops if it has the credentials of another one"
}

variable "environment" {
  type        = string
  description = "prod, staging or local. It is part of every name"
}

variable "database" {
  type = object({
    instance_class = string
    multi_az       = bool
  })
}

variable "nat_gateways" {
  type        = number
  description = "1, or 2 for one in each zone"
}

variable "is_protected" {
  type        = bool
  description = "True where the data matters. Terraform then refuses to delete the database"
}

variable "working_hours" {
  type = object({
    start     = number
    stop      = number
    time_zone = string
  })
  default     = null
  description = "Hours on weekdays. Outside of them the instances and the database are off"
}

variable "password_version" {
  type        = number
  default     = 1
  description = "Raise it to give the database new passwords"
}

variable "emulator" {
  type = object({
    api_addresses = list(string)
    address       = string
  })
  default     = null
  description = <<-TEXT
    Only for the emulator, and the whole difference to AWS: it has no instances that run anything, so containers at
    these addresses stand in for them, and it speaks plain HTTP at its own address.
  TEXT
}
