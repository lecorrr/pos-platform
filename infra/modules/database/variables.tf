variable "name" {
  type = string
}

variable "vpc_id" {
  type = string
}

variable "subnet_ids" {
  type        = list(string)
  description = "Subnets that no route leads out of"
}

variable "clients" {
  type        = map(string)
  description = "Who may connect: a name for the rule and the client's security group"
}

variable "instance_class" {
  type = string
}

variable "multi_az" {
  type        = bool
  description = "A standby in the other zone, which takes over within a minute or two"
}

variable "is_protected" {
  type        = bool
  description = "Whether the data matters: nobody deletes the database by mistake, and backups go back two weeks"
}

variable "password_version" {
  type        = number
  description = "Raise it to change both passwords, see the runbook"
}

variable "working_hours" {
  type = object({
    start     = number
    stop      = number
    time_zone = string
  })
  default     = null
  description = "Hours on weekdays. Outside of them the database is stopped"
}

variable "permissions_boundary" {
  type = string
}
