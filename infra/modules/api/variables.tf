variable "name" {
  type = string
}

variable "release" {
  type = string
}

variable "schema_version" {
  type        = string
  description = "Known only after the migration, so no instance starts before the database is ready for it"
}

variable "password_version" {
  type        = number
  description = "Instances with the old password have to go, so a new version replaces them"
}

variable "image" {
  type        = string
  description = "The container image with registry and tag"
}

variable "repository_arn" {
  type = string
}

variable "architecture" {
  type = string
}

variable "instance_type" {
  type = string
}

variable "capacity" {
  type = object({
    min = number
    max = number
  })
}

variable "working_hours" {
  type = object({
    start     = number
    stop      = number
    time_zone = string
  })
  default     = null
  description = "Hours on weekdays. Outside of them no instance runs"
}

variable "stand_ins" {
  type        = list(string)
  default     = []
  description = "Only for the emulator: the names of the containers that stand in for the instances"
}

variable "permissions_boundary" {
  type = string
}

variable "vpc_id" {
  type = string
}

variable "subnet_ids" {
  type = list(string)
}

variable "certificate_arn" {
  type        = string
  nullable    = true
  description = "For HTTPS between CloudFront and the load balancer. Null only in the emulator"
}

variable "database_security_group_id" {
  type = string
}

variable "secret" {
  type = object({
    name = string
    arn  = string
  })
  description = "Holds POS_DB_PASSWORD. The application reads it at its start, so it is on no disk"
}

variable "receipts_queue_arn" {
  type = string
}

variable "settlements" {
  type = object({
    bucket_arn = string
    queue_arn  = string
  })
}

variable "environment" {
  type        = map(string)
  description = "The settings of the application"
}

variable "log_days" {
  type = number
}

variable "alarm_topic_arns" {
  type = list(string)
}

variable "is_protected" {
  type = bool
}
