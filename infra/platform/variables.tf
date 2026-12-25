variable "account" {
  type        = string
  description = "The number of the AWS account. Terraform stops if it has the credentials of another one"
}

variable "environment" {
  type        = string
  description = "prod, staging or local. It is part of every name"
}

variable "release" {
  type        = string
  description = "What to run: the version that ci/publish.sh has put into this account"

  validation {
    condition     = can(regex("^[0-9A-Za-z][0-9A-Za-z.-]{0,63}$", var.release))
    error_message = "A release is a tag of a container image, such as 1.4.0-3f2a9c1."
  }
}

variable "host" {
  type        = string
  description = "Where the back office and the API are, such as pos.example.com. Receipts are on receipts.pos.example.com"
}

variable "zone" {
  type        = string
  description = "The hosted zone that has the host"
}

variable "alarm_email" {
  type        = string
  description = "Who gets the alarms. AWS sends a letter first that has to be confirmed"
}

variable "architecture" {
  type        = string
  default     = "arm64"
  description = "Graviton costs a fifth less than x86 for the same work"

  validation {
    condition     = contains(["arm64", "x86_64"], var.architecture)
    error_message = "arm64 or x86_64."
  }
}

variable "instance_type" {
  type        = string
  default     = "t4g.small"
  description = "Of the API"
}

variable "capacity" {
  type = object({
    min = number
    max = number
  })
  description = "How many instances of the API there are at least and at most"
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

variable "requests_per_address" {
  type        = number
  default     = 3000
  description = <<-TEXT
    What the firewall lets through from one address in five minutes. A till sends about 15 requests in that time, so
    this is enough for 200 tills behind one address.
  TEXT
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
  description = "Raise it to give the database new passwords, see docs/runbook.md"
}

variable "receipt_days" {
  type    = number
  default = 730
}

variable "log_days" {
  type        = number
  default     = 90
  description = "The log also holds who changed what, see the section on restoring in docs/runbook.md"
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
